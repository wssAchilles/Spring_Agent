package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * NS-DDV 超球面紧致性反事实实体消歧与确定性共指归并器（Phase 13.3，定理 13.3）。
 * <p>
 * 结合源码审计移植自 {@code getzep/graphiti} 的“香农熵门控 + 3-gram Shingles Jaccard”快速零 LLM 去重，
 * 并应用千问 {@code S^1023} 单位超球面直径边界 {@code diam(S^1023) = 2}：
 * 对任意查询上下文 {@code c_q}，当符号时空/修饰词约束权重 {@code beta > 2}（默认 {@code 2.5}）时，
 * 满足约束的真实实体 {@code e*} 在间隔函数 {@code c_q^T u_i + beta * V(e_i; K_q)} 上无条件严格支配任何违背约束的高频干扰实体。
 * </p>
 */
public class CounterfactualEntityDisambiguator {

    public static final double DEFAULT_SYMBOLIC_WEIGHT_BETA = 2.5;
    public static final double DEFAULT_AMBIGUITY_GAMMA = 0.06;
    public static final double NAME_ENTROPY_THRESHOLD = 1.5;
    public static final double MINHASH_JACCARD_THRESHOLD = 0.90;

    public record CandidateEntityProfile(
            String entityName,
            float[] unitVec1024,
            double symbolicConstraintSatisfaction
    ) {
        public CandidateEntityProfile {
            entityName = entityName != null ? entityName.trim() : "";
            symbolicConstraintSatisfaction = Double.isNaN(symbolicConstraintSatisfaction)
                    ? 0.0 : Math.max(0.0, Math.min(1.0, symbolicConstraintSatisfaction));
        }
    }

    private final AtomicLong totalDisambiguations = new AtomicLong(0L);
    private final AtomicLong totalDeterministicMerges = new AtomicLong(0L);
    private final AtomicLong totalAmbiguityForks = new AtomicLong(0L);

    /**
     * 移植自 Graphiti {@code dedup_helpers.py:_name_entropy}：计算规范化名称字符香农熵。
     */
    public static double computeShannonEntropy(String name) {
        if (name == null || name.isBlank()) {
            return 0.0;
        }
        String norm = name.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        if (norm.isEmpty()) {
            return 0.0;
        }
        Map<Character, Integer> counts = new HashMap<>();
        for (int i = 0; i < norm.length(); i++) {
            counts.merge(norm.charAt(i), 1, Integer::sum);
        }
        double entropy = 0.0;
        int len = norm.length();
        for (int cnt : counts.values()) {
            double p = (double) cnt / len;
            entropy -= p * (Math.log(p) / Math.log(2.0));
        }
        return entropy;
    }

    /**
     * 计算两个实体名经规范化后的 3-gram Shingles Jaccard 相似度。
     */
    public static double compute3GramJaccard(String a, String b) {
        Set<String> sa = extract3Grams(a);
        Set<String> sb = extract3Grams(b);
        if (sa.isEmpty() || sb.isEmpty()) {
            return 0.0;
        }
        int inter = 0;
        for (String g : sa) {
            if (sb.contains(g)) {
                inter++;
            }
        }
        int union = sa.size() + sb.size() - inter;
        return union == 0 ? 0.0 : (double) inter / union;
    }

    /**
     * 零 LLM 确定性实体名称共指去重（精确匹配 -> 熵门控 >= 1.5 -> 3-gram Jaccard >= 0.90）。
     */
    public List<String> deduplicateEntityNames(List<String> rawNames) {
        if (rawNames == null || rawNames.isEmpty()) {
            return List.of();
        }
        List<String> canonical = new ArrayList<>();
        Set<String> exactNorms = new HashSet<>();
        for (String raw : rawNames) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String trimmed = raw.trim();
            String norm = trimmed.replaceAll("[^a-zA-Z0-9\\s]", "").replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
            if (norm.isEmpty()) {
                continue;
            }
            if (exactNorms.contains(norm)) {
                totalDeterministicMerges.incrementAndGet();
                continue;
            }
            boolean merged = false;
            if (trimmed.length() >= 6 && trimmed.split("\\s+").length >= 2
                    && computeShannonEntropy(trimmed) >= NAME_ENTROPY_THRESHOLD) {
                for (String existing : canonical) {
                    if (compute3GramJaccard(trimmed, existing) >= MINHASH_JACCARD_THRESHOLD) {
                        merged = true;
                        totalDeterministicMerges.incrementAndGet();
                        break;
                    }
                }
            }
            if (!merged) {
                exactNorms.add(norm);
                canonical.add(trimmed);
            }
        }
        return Collections.unmodifiableList(canonical);
    }

    /**
     * 在千问 {@code S^1023} 上执行 {@code beta > 2} 反事实符号支配实体消歧。
     */
    public EntityDisambiguationReceipt disambiguate(
            String requestId,
            float[] queryContextUnit1024,
            List<CandidateEntityProfile> candidates,
            double symbolicWeightBeta,
            double ambiguityGamma
    ) {
        totalDisambiguations.incrementAndGet();
        String safeReq = requestId != null ? requestId : "";
        double effectiveBeta = symbolicWeightBeta > 2.0 ? symbolicWeightBeta : DEFAULT_SYMBOLIC_WEIGHT_BETA;
        double effectiveGamma = ambiguityGamma > 0.0 ? ambiguityGamma : DEFAULT_AMBIGUITY_GAMMA;

        if (candidates == null || candidates.isEmpty()) {
            return new EntityDisambiguationReceipt(
                    safeReq, "", List.of(), 0, 0.0, effectiveBeta, false,
                    "EMPTY_CANDIDATES", System.currentTimeMillis()
            );
        }

        // 先对同名/近同形候选项做确定性归并（保留符号约束得分最高者）
        Map<String, CandidateEntityProfile> mergedMap = new LinkedHashMap<>();
        int merges = 0;
        for (CandidateEntityProfile c : candidates) {
            if (c == null || c.entityName().isBlank()) {
                continue;
            }
            String matchedKey = null;
            String norm = c.entityName().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
            if (mergedMap.containsKey(norm)) {
                matchedKey = norm;
            } else if (c.entityName().length() >= 6 && computeShannonEntropy(c.entityName()) >= NAME_ENTROPY_THRESHOLD) {
                for (Map.Entry<String, CandidateEntityProfile> e : mergedMap.entrySet()) {
                    if (compute3GramJaccard(c.entityName(), e.getValue().entityName()) >= MINHASH_JACCARD_THRESHOLD) {
                        matchedKey = e.getKey();
                        break;
                    }
                }
            }
            if (matchedKey != null) {
                merges++;
                CandidateEntityProfile prev = mergedMap.get(matchedKey);
                if (c.symbolicConstraintSatisfaction() > prev.symbolicConstraintSatisfaction()) {
                    mergedMap.put(matchedKey, c);
                }
            } else {
                mergedMap.put(norm, c);
            }
        }
        totalDeterministicMerges.addAndGet(merges);

        float[] qVec = (queryContextUnit1024 != null && queryContextUnit1024.length == 1024)
                ? queryContextUnit1024
                : LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(safeReq, 1024);

        record Scored(CandidateEntityProfile prof, double score, double cos) {}
        List<Scored> scored = new ArrayList<>(mergedMap.size());
        for (CandidateEntityProfile p : mergedMap.values()) {
            float[] u = (p.unitVec1024() != null && p.unitVec1024().length == 1024)
                    ? p.unitVec1024()
                    : LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(p.entityName(), 1024);
            double cos = cosine(qVec, u);
            double score = cos + effectiveBeta * p.symbolicConstraintSatisfaction();
            scored.add(new Scored(p, score, cos));
        }
        scored.sort((a, b) -> Double.compare(b.score(), a.score()));

        String winner = scored.get(0).prof().entityName();
        double margin = scored.size() >= 2 ? Math.max(0.0, scored.get(0).score() - scored.get(1).score()) : 1.0;
        boolean symTie = scored.size() >= 2
                && Math.abs(scored.get(0).prof().symbolicConstraintSatisfaction()
                        - scored.get(1).prof().symbolicConstraintSatisfaction()) <= 1e-6;
        boolean forkReq = symTie && margin <= effectiveGamma;
        List<String> retained = new ArrayList<>();
        retained.add(winner);
        if (forkReq && scored.size() >= 2) {
            retained.add(scored.get(1).prof().entityName());
            totalAmbiguityForks.incrementAndGet();
        }
        String rationale = forkReq
                ? "SYMBOLIC_TIE_WITHIN_GAMMA_RETAIN_TOP2"
                : "COUNTERFACTUAL_BETA_DOMINANCE_SELECTED";
        return new EntityDisambiguationReceipt(
                safeReq, winner, retained, merges, margin, effectiveBeta, forkReq,
                rationale, System.currentTimeMillis()
        );
    }

    private static Set<String> extract3Grams(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        String norm = raw.replaceAll("[^a-zA-Z0-9\\s]", "").replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
        if (norm.length() < 3) {
            return norm.isEmpty() ? Set.of() : Set.of(norm);
        }
        Set<String> set = new HashSet<>();
        for (int i = 0; i <= norm.length() - 3; i++) {
            set.add(norm.substring(i, i + 3));
        }
        return set;
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0.0;
        double na = 0.0;
        double nb = 0.0;
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        double denom = Math.sqrt(na * nb);
        return denom <= 1e-12 ? 0.0 : Math.max(-1.0, Math.min(1.0, dot / denom));
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalDisambiguations", totalDisambiguations.get());
        map.put("totalDeterministicMerges", totalDeterministicMerges.get());
        map.put("totalAmbiguityForks", totalAmbiguityForks.get());
        return Collections.unmodifiableMap(map);
    }
}

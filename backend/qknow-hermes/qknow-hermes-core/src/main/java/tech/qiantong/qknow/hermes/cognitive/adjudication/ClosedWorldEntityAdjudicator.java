package tech.qiantong.qknow.hermes.cognitive.adjudication;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v14 (Phase 19.1, CW-ESA) 闭世界候选集约束判别器（定理 19.1）。
 * <p>
 * 针对“主通道与常规 QIC/DHV 恢复双 0 语料命中对称拒绝死锁”场景，在严格冻结静态单根 SystemMessage
 * 的黑盒 DeepSeek API 约束下，将自由开放式生成投影回从检索语料抽取的有限闭世界字面支撑实体集
 * {@code V_CW = {E1, ..., EK}}（{@code K <= 12}），绝不回显错误先验明文，强制输出满足语料命中 {@code >= 1}。
 * </p>
 */
public class ClosedWorldEntityAdjudicator {

    public static final int DEFAULT_MAX_CANDIDATES = 12;
    public static final int DEFAULT_EMBED_RERANK_CANDIDATES = 24;

    private static final Pattern COMMA_GEO_PATTERN = Pattern.compile(
            "\\b([A-Z][a-zA-Z'\\-]{1,22}(?:\\s+[A-Z][a-zA-Z'\\-]{1,22}){0,2},\\s+[A-Z][a-zA-Z'\\-]{2,22}(?:\\s+[A-Z][a-zA-Z'\\-]{2,18})?)\\b"
    );
    private static final Pattern PROPER_SPAN_PATTERN = Pattern.compile(
            "\\b([A-Z][a-zA-Z0-9'\\-]{1,24}(?:\\s+(?:of|the|and|for|in|de|la|du|van|von)?\\s*[A-Z][a-zA-Z0-9'\\-]{1,24}){0,3})\\b"
    );
    private static final Pattern LOCATION_CONTEXT_PATTERN = Pattern.compile(
            "(?i)\\b(?:in|at|from|born\\s+in|birthplace|burial\\s+place|located\\s+in|capital\\s+of|city\\s+of|town\\s+of)\\s+([A-Z][a-zA-Z'\\-]{1,22}(?:\\s+[A-Z][a-zA-Z'\\-]{1,22}){0,2})\\b"
    );
    private static final Pattern ACRONYM_ENTITY_PATTERN = Pattern.compile("\\b([A-Z]{2,6})\\b");
    private static final Pattern QUOTED_PHRASE_PATTERN = Pattern.compile("[\"“]([^\"”]{2,64})[\"”]");
    private static final Pattern FINAL_ANSWER_PATTERN = Pattern.compile("(?is)final\\s+answer\\s*:\\s*(.+)$");
    private static final Pattern CODE_TAG_PATTERN = Pattern.compile("(?i)^\\[?(E\\d{1,2})\\]?(?:[:\\s\\-]+(.*))?$");

    private static final Set<String> STOP_ACRONYM_UPPER = Set.of(
            "THE", "AND", "FOR", "NOT", "ARE", "WAS", "HAS", "HAD", "BUT", "ALL", "CAN", "ONE", "TWO",
            "HER", "HIS", "OUR", "ITS", "OUT", "USE", "ANY", "NEW", "OLD", "WHO", "WHY", "HOW",
            "USA", "PDF", "CSV", "JSON", "HTTP", "HTTPS", "SQL", "UTC", "GMT", "EST", "PST", "EDT", "PDT",
            "AM", "PM", "AD", "BC", "BCE", "CE", "II", "III", "IV", "VI", "VII", "VIII", "IX", "XI", "XII",
            "NO", "YES", "OK", "ID", "VS", "OR", "IN", "ON", "AT", "TO", "OF", "BY", "AS", "AN", "IT"
    );

    private static final Set<String> STOP_ENTITY_LOWER = Set.of(
            "the", "in", "on", "at", "after", "before", "during", "when", "where", "which", "who",
            "whom", "whose", "what", "this", "that", "these", "those", "there", "also", "however",
            "president", "united states", "republican", "democratic", "american", "state", "states",
            "country", "city", "town", "county", "elected", "election", "presidential", "january",
            "february", "march", "april", "may", "june", "july", "august", "september", "october",
            "november", "december", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"
    );

    public record ClosedWorldCandidate(
            String code,
            String verbatimEntity,
            String supportingTitle,
            String evidenceSnippet,
            int corpusHitCount,
            double sphereCosine,
            double consensusScore
    ) {
        public ClosedWorldCandidate {
            code = code != null ? code : "E1";
            verbatimEntity = verbatimEntity != null ? verbatimEntity.trim() : "";
            supportingTitle = supportingTitle != null ? supportingTitle : "";
            evidenceSnippet = evidenceSnippet != null ? evidenceSnippet : "";
        }
    }

    public record ClosedWorldAdjudicationReceipt(
            String requestId,
            boolean resolvedWithinClosedWorld,
            String selectedCode,
            String selectedVerbatimEntity,
            int corpusHitCount,
            String repairedFullOutput,
            List<String> defectCodes,
            List<ClosedWorldCandidate> candidateSet,
            long auditedAtMs
    ) {
        public ClosedWorldAdjudicationReceipt {
            requestId = requestId != null ? requestId : "";
            selectedCode = selectedCode != null ? selectedCode : "";
            selectedVerbatimEntity = selectedVerbatimEntity != null ? selectedVerbatimEntity : "";
            repairedFullOutput = repairedFullOutput != null ? repairedFullOutput : "";
            defectCodes = List.copyOf(Objects.requireNonNullElse(defectCodes, List.of()));
            candidateSet = List.copyOf(Objects.requireNonNullElse(candidateSet, List.of()));
        }
    }

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final AtomicLong totalClosedWorldExtractions = new AtomicLong(0L);
    private final AtomicLong totalClosedWorldResolutions = new AtomicLong(0L);

    public ClosedWorldEntityAdjudicator() {
        this(null);
    }

    public ClosedWorldEntityAdjudicator(UnitSphereEmbeddingResolver embeddingResolver) {
        this.embeddingResolver = embeddingResolver;
    }

    /**
     * 零 LLM 从正交段落集与全语料提取有限闭世界候选实体集合 {@code E1..EK}，严格剔除 0 命中先验明文。
     */
    public List<ClosedWorldCandidate> extractClosedWorldCandidates(
            String question,
            List<String> priorityPassages,
            List<String> allCorpusPassages,
            String forbiddenPriorSpan,
            int maxCandidates
    ) {
        totalClosedWorldExtractions.incrementAndGet();
        String safeQ = question != null ? question.trim() : "";
        String lowerQ = safeQ.toLowerCase(Locale.ROOT);
        int cap = maxCandidates > 0 ? maxCandidates : DEFAULT_MAX_CANDIDATES;
        String forbiddenLower = forbiddenPriorSpan != null ? forbiddenPriorSpan.trim().toLowerCase(Locale.ROOT) : "";

        boolean geoTarget = containsAny(lowerQ, "where", "birth place", "birthplace", "city", "town", "location", "place", "country", "state");
        boolean personTarget = containsAny(lowerQ, "who ", "whom", "whose name", "president", "author", "founder", "director");

        List<String> orderedPassages = new ArrayList<>();
        Set<String> seenPassages = new LinkedHashSet<>();
        Set<String> prioritySet = new LinkedHashSet<>();
        if (priorityPassages != null) {
            for (String p : priorityPassages) {
                if (p != null && !p.isBlank() && seenPassages.add(p)) {
                    orderedPassages.add(p);
                    prioritySet.add(p);
                }
            }
        }
        if (allCorpusPassages != null) {
            for (String p : allCorpusPassages) {
                if (p != null && !p.isBlank() && seenPassages.add(p)) {
                    orderedPassages.add(p);
                }
            }
        }
        if (orderedPassages.isEmpty()) {
            return List.of();
        }

        float[] qCoarseVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(
                safeQ.length() > 512 ? safeQ.substring(0, 512) : safeQ, 1024);
        Map<String, CandidateAccumulator> accMap = new LinkedHashMap<>();

        for (String passage : orderedPassages) {
            String[] lines = passage.split("\\r?\\n", 2);
            String title = lines[0].trim();
            boolean isPriority = prioritySet.contains(passage);
            String lowerPassage = passage.toLowerCase(Locale.ROOT);

            Set<String> locationBoosted = extractMatches(LOCATION_CONTEXT_PATTERN, passage, 1);
            Set<String> geoSpans = extractMatches(COMMA_GEO_PATTERN, passage, 1);
            Set<String> properSpans = extractMatches(PROPER_SPAN_PATTERN, passage, 1);
            Set<String> acronymSpans = extractMatches(ACRONYM_ENTITY_PATTERN, passage, 1);
            Set<String> quotedSpans = extractMatches(QUOTED_PHRASE_PATTERN, passage, 1);

            Set<String> combined = new LinkedHashSet<>();
            combined.addAll(geoSpans);
            combined.addAll(locationBoosted);
            combined.addAll(properSpans);
            combined.addAll(acronymSpans);
            combined.addAll(quotedSpans);

            for (String rawSpan : combined) {
                String clean = normalizeCandidateSpan(rawSpan);
                if (!isEligibleEntitySpan(clean, lowerQ, forbiddenLower)) {
                    continue;
                }
                String canonKey = clean.toLowerCase(Locale.ROOT);
                CandidateAccumulator acc = accMap.computeIfAbsent(canonKey, k -> new CandidateAccumulator(clean));
                acc.passageRefs.add(title);
                if (isPriority) {
                    acc.inPriorityPassage = true;
                }
                if (geoSpans.contains(rawSpan) || locationBoosted.contains(rawSpan)) {
                    acc.geoAnchorBoost = true;
                }
                if (acc.bestSnippet.isBlank() || isPriority) {
                    acc.bestTitle = title;
                    acc.bestSnippet = extractLocalSnippet(passage, lowerPassage, canonKey);
                }
            }
        }

        if (accMap.isEmpty()) {
            return List.of();
        }

        // 第一阶段：零 HTTP 局部哈希余弦 + 结构先验粗排，收敛候选至 Top-24 消除 N+1 串行 HTTP 嵌入风暴
        record CoarseScoredCandidate(
                CandidateAccumulator acc,
                int hits,
                double structuralBonus,
                String snippetCtx,
                double coarseScore
        ) {}
        List<CoarseScoredCandidate> coarseList = new ArrayList<>(accMap.size());
        for (CandidateAccumulator acc : accMap.values()) {
            int hits = countCorpusHits(acc.verbatim, allCorpusPassages != null ? allCorpusPassages : orderedPassages);
            if (hits <= 0) {
                continue;
            }
            String titlePrefix = acc.bestTitle.length() > 120 ? acc.bestTitle.substring(0, 120) : acc.bestTitle;
            String snippetCtx = acc.bestSnippet + " (" + titlePrefix + ")";
            String clampedCtx = snippetCtx.length() > 512 ? snippetCtx.substring(0, 512) : snippetCtx;
            float[] coarseVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(clampedCtx, 1024);
            double coarseCos = computeCosine(qCoarseVec, coarseVec);
            double bonus = (acc.inPriorityPassage ? 0.28 : 0.0)
                    + (geoTarget && acc.geoAnchorBoost ? 0.32 : 0.0)
                    + (geoTarget && acc.verbatim.contains(",") ? 0.14 : 0.0)
                    + (personTarget && !acc.verbatim.contains(",") && acc.verbatim.contains(" ") ? 0.16 : 0.0)
                    + Math.min(0.25, Math.max(0, acc.passageRefs.size() - 1) * 0.12);
            double coarseScore = coarseCos + bonus + Math.min(0.10, hits * 0.02);
            coarseList.add(new CoarseScoredCandidate(acc, hits, bonus, snippetCtx, coarseScore));
        }

        if (coarseList.isEmpty()) {
            return List.of();
        }

        coarseList.sort(Comparator.comparingDouble(CoarseScoredCandidate::coarseScore).reversed()
                .thenComparing(Comparator.comparingInt(CoarseScoredCandidate::hits).reversed())
                .thenComparing(c -> c.acc().verbatim));

        int rerankLimit = Math.min(Math.max(cap, DEFAULT_EMBED_RERANK_CANDIDATES), coarseList.size());
        float[] qVec = resolveUnit(safeQ);

        // 第二阶段：仅对 Top-24 粗排候选执行精确 Embedding 精排
        List<ClosedWorldCandidate> scored = new ArrayList<>(rerankLimit);
        for (int i = 0; i < rerankLimit; i++) {
            CoarseScoredCandidate c = coarseList.get(i);
            double cos = computeCosine(qVec, resolveUnit(c.snippetCtx()));
            double consensus = cos + c.structuralBonus();
            scored.add(new ClosedWorldCandidate(
                    "E0", c.acc().verbatim, c.acc().bestTitle, c.acc().bestSnippet, c.hits(), cos, consensus
            ));
        }

        scored.sort(Comparator.comparingDouble(ClosedWorldCandidate::consensusScore).reversed()
                .thenComparing(Comparator.comparingInt(ClosedWorldCandidate::corpusHitCount).reversed())
                .thenComparing(ClosedWorldCandidate::verbatimEntity));

        List<ClosedWorldCandidate> top = new ArrayList<>(Math.min(cap, scored.size()));
        for (int i = 0; i < Math.min(cap, scored.size()); i++) {
            ClosedWorldCandidate c = scored.get(i);
            top.add(new ClosedWorldCandidate(
                    "E" + (i + 1), c.verbatimEntity(), c.supportingTitle(),
                    c.evidenceSnippet(), c.corpusHitCount(), c.sphereCosine(), c.consensusScore()
            ));
        }
        return Collections.unmodifiableList(top);
    }

    /**
     * 构造前缀守恒的单轮闭世界约束判别提示词（绝不出现错误先验实体明文）。
     */
    public String buildPrefixInvariantClosedWorldPrompt(
            String question,
            List<ClosedWorldCandidate> candidates
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("[CW-ESA Closed-World Entity Adjudication Active]\n");
        sb.append("Your prior candidate was rejected because it had 0 verbatim occurrences in the retrieved corpus.\n");
        sb.append("Do NOT invoke any tools. Select the single entity from the verified closed-world candidate set below that strictly answers the question based on the accompanying evidence snippet.\n");
        sb.append("End your response with ONE last line strictly formatted as: Final Answer: <exact verbatim entity from the list>\n\n");
        sb.append("Question: ").append(question != null ? question : "").append("\n\n");
        sb.append("Verified Closed-World Candidates:\n");
        if (candidates != null) {
            for (ClosedWorldCandidate c : candidates) {
                sb.append("[").append(c.code()).append("] ")
                        .append(c.verbatimEntity())
                        .append(" (title=\"").append(c.supportingTitle())
                        .append("\", hits=").append(c.corpusHitCount())
                        .append(") | snippet: ").append(c.evidenceSnippet())
                        .append("\n");
            }
        }
        return sb.toString();
    }

    /**
     * 审验闭世界输出是否严格落在 {@code V_CW} 内且具备全语料字面支撑（{@code hits >= 1}）。
     */
    public ClosedWorldAdjudicationReceipt verifyClosedWorldSelection(
            String requestId,
            String rawModelOutput,
            List<ClosedWorldCandidate> candidates,
            List<String> fullCorpusPassages
    ) {
        String safeReq = requestId != null ? requestId : "req-cwesa";
        List<ClosedWorldCandidate> safeCandidates = candidates != null ? candidates : List.of();
        if (rawModelOutput == null || rawModelOutput.isBlank() || safeCandidates.isEmpty()) {
            return new ClosedWorldAdjudicationReceipt(
                    safeReq, false, "", "", 0, "", List.of(), safeCandidates, System.currentTimeMillis()
            );
        }
        String finalSpan = extractFinalSpan(rawModelOutput).trim();
        ClosedWorldCandidate matched = matchClosedWorldCandidate(finalSpan, safeCandidates);
        if (matched == null) {
            return new ClosedWorldAdjudicationReceipt(
                    safeReq, false, "", finalSpan, 0, "", List.of(), safeCandidates, System.currentTimeMillis()
            );
        }

        int hits = fullCorpusPassages != null && !fullCorpusPassages.isEmpty()
                ? countCorpusHits(matched.verbatimEntity(), fullCorpusPassages)
                : matched.corpusHitCount();
        if (hits <= 0) {
            return new ClosedWorldAdjudicationReceipt(
                    safeReq, false, matched.code(), matched.verbatimEntity(), 0, "", List.of(),
                    safeCandidates, System.currentTimeMillis()
            );
        }

        totalClosedWorldResolutions.incrementAndGet();
        String repairedOut = "Verified closed-world corpus span [" + matched.code() + "] in \""
                + matched.supportingTitle() + "\".\nFinal Answer: " + matched.verbatimEntity();
        return new ClosedWorldAdjudicationReceipt(
                safeReq,
                true,
                matched.code(),
                matched.verbatimEntity(),
                hits,
                repairedOut,
                List.of("CWESA_CLOSED_WORLD_ENTITY_PROJECTED"),
                safeCandidates,
                System.currentTimeMillis()
        );
    }

    private static ClosedWorldCandidate matchClosedWorldCandidate(String finalSpan, List<ClosedWorldCandidate> candidates) {
        if (finalSpan == null || finalSpan.isBlank()) {
            return null;
        }
        String cleanSpan = finalSpan.replaceAll("^[\\[\\]\"']+|[\"']+$", "").trim();
        // 1. 优先精确匹配 verbatimEntity
        for (ClosedWorldCandidate c : candidates) {
            if (c.verbatimEntity().equalsIgnoreCase(cleanSpan)) {
                return c;
            }
        }
        // 2. 兼容模型仅输出 [E1] 或 "E1: Plymouth Notch"
        Matcher cm = CODE_TAG_PATTERN.matcher(finalSpan.trim());
        if (cm.matches()) {
            String code = cm.group(1).toUpperCase(Locale.ROOT);
            for (ClosedWorldCandidate c : candidates) {
                if (c.code().equalsIgnoreCase(code)) {
                    return c;
                }
            }
        }
        // 3. 兼容前缀带标点或轻微包含唯一候选
        String lowerClean = cleanSpan.toLowerCase(Locale.ROOT);
        ClosedWorldCandidate uniqueContains = null;
        for (ClosedWorldCandidate c : candidates) {
            String entLower = c.verbatimEntity().toLowerCase(Locale.ROOT);
            if (lowerClean.contains(entLower) || (lowerClean.length() >= 5 && entLower.startsWith(lowerClean))) {
                if (uniqueContains != null) {
                    return null;
                }
                uniqueContains = c;
            }
        }
        return uniqueContains;
    }

    private static Set<String> extractMatches(Pattern pattern, String text, int groupIdx) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            String val = m.group(groupIdx);
            if (val != null && !val.isBlank()) {
                out.add(val.trim());
            }
        }
        return out;
    }

    private static String normalizeCandidateSpan(String raw) {
        return raw == null ? "" : raw.replaceAll("\\s+", " ").replaceAll("[.;:!?]+$", "").trim();
    }

    private static boolean isEligibleEntitySpan(String span, String questionLower, String forbiddenLower) {
        if (span == null || span.length() < 2 || span.length() > 70) {
            return false;
        }
        String lower = span.toLowerCase(Locale.ROOT);
        if (STOP_ENTITY_LOWER.contains(lower)) {
            return false;
        }
        if (!forbiddenLower.isBlank() && lower.equals(forbiddenLower)) {
            return false;
        }
        // 避免把问句里早已给出的整段锚点词当作未知目标实体候选
        if (questionLower.contains(lower) && !lower.contains(",")) {
            return false;
        }
        // 放行合法全大写缩写实体（如 NBC / BBC / CNN 等），过滤通用功能词缩写
        if (span.matches("[A-Z]{2,6}")) {
            return !STOP_ACRONYM_UPPER.contains(span);
        }
        if (span.length() < 3) {
            return false;
        }
        String[] words = span.split("\\s+");
        if (words.length == 1 && span.length() < 4) {
            return false;
        }
        return !STOP_ENTITY_LOWER.contains(words[0].toLowerCase(Locale.ROOT)) || words.length >= 2;
    }

    private static String extractLocalSnippet(String passage, String lowerPassage, String entityLower) {
        int idx = lowerPassage.indexOf(entityLower);
        if (idx < 0) {
            String clean = passage.replaceAll("\\s+", " ");
            return clean.length() > 180 ? clean.substring(0, 180) + "..." : clean;
        }
        int start = Math.max(0, idx - 85);
        int end = Math.min(passage.length(), idx + entityLower.length() + 95);
        return passage.substring(start, end).replaceAll("\\s+", " ").trim();
    }

    private static int countCorpusHits(String entity, List<String> corpus) {
        if (entity == null || entity.isBlank() || corpus == null) {
            return 0;
        }
        String lowerEnt = entity.toLowerCase(Locale.ROOT);
        int hits = 0;
        for (String doc : corpus) {
            if (doc != null && doc.toLowerCase(Locale.ROOT).contains(lowerEnt)) {
                hits++;
            }
        }
        return hits;
    }

    private static boolean containsAny(String hay, String... needles) {
        for (String n : needles) {
            if (hay.contains(n)) {
                return true;
            }
        }
        return false;
    }

    private static String extractFinalSpan(String out) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(out);
        if (m.find()) {
            return m.group(1).trim();
        }
        String[] lines = out.trim().split("\\r?\\n");
        return lines.length > 0 ? lines[lines.length - 1].trim() : out.trim();
    }

    private float[] resolveUnit(String text) {
        String clamped = text.length() > 512 ? text.substring(0, 512) : text;
        if (embeddingResolver != null) {
            return embeddingResolver.resolveUnit1024(clamped);
        }
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(clamped, 1024);
    }

    private static double computeCosine(float[] a, float[] b) {
        if (a == null || b == null) {
            return 0.0;
        }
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

    private static final class CandidateAccumulator {
        final String verbatim;
        final Set<String> passageRefs = new LinkedHashSet<>();
        boolean inPriorityPassage = false;
        boolean geoAnchorBoost = false;
        String bestTitle = "";
        String bestSnippet = "";

        CandidateAccumulator(String verbatim) {
            this.verbatim = verbatim;
        }
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalClosedWorldExtractions", totalClosedWorldExtractions.get());
        stats.put("totalClosedWorldResolutions", totalClosedWorldResolutions.get());
        return Collections.unmodifiableMap(stats);
    }
}

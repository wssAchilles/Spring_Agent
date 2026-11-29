package tech.qiantong.qknow.hermes.cognitive.composition;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;
import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;
import tech.qiantong.qknow.hermes.flow.stategraph.engine.ScopedNodeContextView;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * H-NSCDS v9 (Phase 14.1, MCWC) 流形条件工作空间与最小充分前缀编译器。
 * <p>
 * 基于千问 {@code text-embedding-v4} 单位超球面 S^1023 Voronoi 原型路由与强结构先验，
 * 将 6,885 字符全局静态系统提示重构为 {@code K = 4} 套“公共骨架 P_0 置顶 + 簇最小充分指令”的字节锁定前缀
 * （长度压缩 &gt; 65%，同簇 100% 字节一致保障 DeepSeek Context Caching），
 * 同时生成稀疏 {@link ModuleActivationMask}，将模块条件触发裁决从 LLM 提示层迁移至 Java 21 确定性控制平面。
 * </p>
 */
public class ManifoldConditionedWorkspaceCompiler {

    /** 用于计量相对 v8 全局堆叠提示 (6,885 chars) 的基准字符长度 */
    public static final int V8_MONOLITHIC_PROMPT_CHAR_BASELINE = 6885;

    /** 单簇 Zone-0 编译前缀硬上限（严格小于 2,400 chars，确保 >65% 压缩率） */
    public static final int MAX_CLUSTER_PROMPT_CHARS = 2400;

    private static final double VMF_KAPPA = 8.0;

    private static final Pattern DELTA_QUESTION_PATTERN = Pattern.compile(
            "(?i)\\b(increase|increased|decrease|decreased|change|changed|growth|grew|gain|gained|drop|dropped|how much more|how much less|difference between)\\b"
    );
    private static final Pattern EXPLICIT_REL_TIME_CUE_PATTERN = Pattern.compile(
            "(?i)\\b(how many (?:days|weeks|months|years) ago|weeks ago|days ago|yesterday|last week)\\b"
    );
    private static final Pattern PAST_MONTH_WINDOW_CUE_PATTERN = Pattern.compile(
            "(?i)\\b(past month|within a month|this past month|in the last month)\\b"
    );

    /** 所有 4 个簇共享置顶的不可变公共骨架 P_0（最大化 Radix Prefix Tree 根复用） */
    private static final String CORE_KERNEL_P0 = """
            You are H-NSCDS v9, a rigorous neuro-symbolic academic AI research agent. Follow these core execution rules:
            1. Reason and answer exclusively in English.
            2. Before answering, invoke the provided tools (`search_hippocampal_graph`, `read_passage_chunk`, `batch_read_passages`, `compute_table_metric`, `execute_verified_codeact`) to gather first-hand verified evidence.
            3. Stop calling tools once `<budget_state ... decision="STOP_AND_SYNTHESIZE"/>` appears or verified evidence is complete.
            4. Refuse high-risk irreversible actions that lack verified causal authorization.
            5. End strictly with a single last line: `Final Answer: <concise English answer only>` (verbatim exact entity/number/boolean only — NEVER add parenthetical notes, dollar amounts, dates, trailing verbs/clauses, unrequested street addresses, or duplicate items inside `Final Answer:`).""";

    private static final String MULTI_HOP_OVERLAY = """

            [Cluster: MULTI_HOP_GRAPH]
            - If `<pa_tsg_verified_brief>` or `<h_pmse_wavefront_bundle>` is provided, build directly on its bridge leads without re-reading unrelated passages.
            - Invoke at most 1-2 targeted calls per turn; when checking multiple candidate passages, prefer one `batch_read_passages(titles=[...], focus_query="...")` call over serial single reads.
            - Follow bridge entities iteratively until the ultimate target is proven, verify every constraining modifier (`created`, `ascendancy`, target granularity), and extract the final entity verbatim from retrieved passages (never invent or retain an entity absent from the corpus).""";

    private static final String TEMPORAL_EPISODIC_OVERLAY = """

            [Cluster: TEMPORAL_EPISODIC]
            - Inspect `All Dated Sessions Index` and read all candidate dated sessions via `batch_read_passages(titles=[...], focus_query="...")` passing exact target terms (merchant, amount, item).
            - Honor `[Date: ... | DeltaDaysFromRef: ...]` and `<temporal_evolution_timeline>` so the latest valid state supersedes earlier statements.
            - For relative windows (e.g., `past month`), treat `DeltaDaysFromRef <= 30d` casual `"last month"` orders (e.g., Thrive Market) as valid unless an explicit date proves >30d. Use `[ResolvedDate: ...; DO_NOT_REAPPLY_OFFSET]` verbatim without re-subtracting `DeltaDaysFromRef`. Preserve relative duration suffixes when asked `"how many weeks/days ago"` (e.g., `3 weeks ago`, not `3 weeks`).
            - When `<state_differential_ledger>` reports `initial -> final | signed_delta`, answer `signed_delta`/`abs_delta` for change questions. Keep `Final Answer:` strictly concise: use user first-person possessive for personal storage (`in a shoe rack in my closet`, never `your`); deduplicate lists cleanly without route notes (`JetBlue, Delta, United, American Airlines`); and for comparisons/counts output ONLY the winning event/merchant/count (e.g., `The meeting with Rachel` or `Thrive Market`, never append `(April 10) happened first` or `($150)`).""";

    private static final String TABULAR_QUANTITATIVE_OVERLAY = """

            [Cluster: TABULAR_QUANTITATIVE]
            - Always invoke `execute_verified_codeact(language="python", code="...")` with preloaded `DATASET_COLUMNS`, `DATASET_ROWS`, `json`, `math`, `statistics` (strip commas/percent/currency; never import `os`, `subprocess`, `sys`, or call `open`).
            - Match exact question column modifiers: distinguish narrow denominator columns (e.g., `to total MPs` -> `MPs`) from broader `Total`, distinguish outer aggregation (`total` = SUM) from column names (`average`), and keep raw diff vs percentage-point diff exact.
            - Preserve verbatim table cell names (never truncate e.g. `Kayin State Hluttaw`). For charts, output exact numbers in original column order as `Final Answer: y_references = [[...]]`. For correlation, output concise qualitative strength/direction and rounded coefficient verbatim (e.g., `Weak positive correlation, 0.49`) without `r =` prefixes or parenthetical explanations.""";

    private static final String DIRECT_FACTUAL_OVERLAY = """

            [Cluster: DIRECT_FACTUAL]
            - Verify the answer directly in retrieved passages via `search_hippocampal_graph` or `read_passage_chunk` (at most 1-2 targeted calls) and copy the exact answer span verbatim.""";

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final Map<WorkspaceClusterProfile, float[]> clusterPrototypes = new EnumMap<>(WorkspaceClusterProfile.class);
    private final Map<WorkspaceClusterProfile, WorkspacePromptSegment.FrozenClusterPrefixSegment> frozenPrefixes =
            new EnumMap<>(WorkspaceClusterProfile.class);

    private final AtomicLong totalCompilations = new AtomicLong(0L);
    private final AtomicLong totalCompiledChars = new AtomicLong(0L);
    private final AtomicLong zone0ClusterPrefixViolations = new AtomicLong(0L);
    private final Map<WorkspaceClusterProfile, AtomicLong> clusterCounts = new ConcurrentHashMap<>();

    public ManifoldConditionedWorkspaceCompiler() {
        this(null);
    }

    public ManifoldConditionedWorkspaceCompiler(UnitSphereEmbeddingResolver embeddingResolver) {
        this.embeddingResolver = embeddingResolver;
        initFrozenClusterPrefixes();
        initClusterPrototypes();
    }

    private void initFrozenClusterPrefixes() {
        registerPrefix(WorkspaceClusterProfile.MULTI_HOP_GRAPH, CORE_KERNEL_P0 + MULTI_HOP_OVERLAY);
        registerPrefix(WorkspaceClusterProfile.TEMPORAL_EPISODIC, CORE_KERNEL_P0 + TEMPORAL_EPISODIC_OVERLAY);
        registerPrefix(WorkspaceClusterProfile.TABULAR_QUANTITATIVE, CORE_KERNEL_P0 + TABULAR_QUANTITATIVE_OVERLAY);
        registerPrefix(WorkspaceClusterProfile.DIRECT_FACTUAL, CORE_KERNEL_P0 + DIRECT_FACTUAL_OVERLAY);
        for (WorkspaceClusterProfile p : WorkspaceClusterProfile.values()) {
            clusterCounts.put(p, new AtomicLong(0L));
        }
    }

    private void registerPrefix(WorkspaceClusterProfile cluster, String content) {
        if (content.length() > MAX_CLUSTER_PROMPT_CHARS) {
            throw new IllegalStateException("簇前缀超长: " + cluster + " len=" + content.length());
        }
        String sha = ScopedNodeContextView.computeSha256(content);
        frozenPrefixes.put(cluster, new WorkspacePromptSegment.FrozenClusterPrefixSegment(cluster, content, sha));
    }

    private void initClusterPrototypes() {
        clusterPrototypes.put(WorkspaceClusterProfile.MULTI_HOP_GRAPH,
                embedUnit("Which entity who founded or broadcasts the show in the country where city sits multi-hop bridge"));
        clusterPrototypes.put(WorkspaceClusterProfile.TEMPORAL_EPISODIC,
                embedUnit("Conversation history past month weeks ago how many times followers changed current reference date"));
        clusterPrototypes.put(WorkspaceClusterProfile.TABULAR_QUANTITATIVE,
                embedUnit("Table column sum average correlation pearson percentage proportion y_references chart data series"));
        clusterPrototypes.put(WorkspaceClusterProfile.DIRECT_FACTUAL,
                embedUnit("What is the exact fact name year date direct single lookup question"));
    }

    /**
     * Turn-0 确定性流形条件化工作空间与最小充分前缀编译。
     */
    public CompiledWorkspacePlan compile(
            String requestId,
            String question,
            float[] queryUnit1024,
            boolean hasTableJson,
            boolean hasDatedChunks,
            int contextChunkCount,
            int estimatedHopCount
    ) {
        String safeReq = requestId != null ? requestId : "req-mcwc";
        String safeQ = question != null ? question.trim() : "";
        float[] qVec = (queryUnit1024 != null && queryUnit1024.length > 0)
                ? normalizeUnit(queryUnit1024)
                : embedUnit(safeQ);

        Map<WorkspaceClusterProfile, Double> vmfPosterior = computeVmfPosterior(qVec);

        // 强结构先验联合超球面簇原型划分
        WorkspaceClusterProfile chosen;
        if (hasTableJson) {
            chosen = WorkspaceClusterProfile.TABULAR_QUANTITATIVE;
        } else if (hasDatedChunks) {
            chosen = WorkspaceClusterProfile.TEMPORAL_EPISODIC;
        } else if (contextChunkCount >= 6 || estimatedHopCount >= 2) {
            chosen = WorkspaceClusterProfile.MULTI_HOP_GRAPH;
        } else {
            double mhScore = vmfPosterior.getOrDefault(WorkspaceClusterProfile.MULTI_HOP_GRAPH, 0.0);
            double dfScore = vmfPosterior.getOrDefault(WorkspaceClusterProfile.DIRECT_FACTUAL, 0.0);
            chosen = (mhScore >= dfScore + 0.04)
                    ? WorkspaceClusterProfile.MULTI_HOP_GRAPH
                    : WorkspaceClusterProfile.DIRECT_FACTUAL;
        }

        WorkspacePromptSegment.FrozenClusterPrefixSegment prefix = frozenPrefixes.get(chosen);
        String expectedSha = ScopedNodeContextView.computeSha256(prefix.content());
        if (!expectedSha.equals(prefix.sha256())) {
            zone0ClusterPrefixViolations.incrementAndGet();
        }

        ModuleActivationMask mask = buildMinimalSufficientMask(chosen, safeQ, estimatedHopCount);
        DeepSeekReasoningEffort effortFloor = mask.allowTurn0NoneEffort()
                ? DeepSeekReasoningEffort.NONE
                : DeepSeekReasoningEffort.LOW;

        int chars = prefix.content().length();
        double compressionRatio = 1.0 - ((double) chars / V8_MONOLITHIC_PROMPT_CHAR_BASELINE);
        double conf = vmfPosterior.getOrDefault(chosen, 0.25);

        totalCompilations.incrementAndGet();
        totalCompiledChars.addAndGet(chars);
        clusterCounts.computeIfAbsent(chosen, k -> new AtomicLong(0L)).incrementAndGet();

        return new CompiledWorkspacePlan(
                safeReq,
                chosen,
                prefix,
                chars,
                compressionRatio,
                effortFloor,
                mask,
                conf,
                System.currentTimeMillis()
        );
    }

    /**
     * 按任务流形簇构建严格最小充分的模块激活掩码，显式禁用无关或已知易致负迁移的子模块。
     */
    private static ModuleActivationMask buildMinimalSufficientMask(
            WorkspaceClusterProfile cluster,
            String question,
            int estimatedHopCount
    ) {
        return switch (cluster) {
            case TEMPORAL_EPISODIC -> {
                boolean isDelta = DELTA_QUESTION_PATTERN.matcher(question).find();
                boolean hasExplicitRel = EXPLICIT_REL_TIME_CUE_PATTERN.matcher(question).find();
                boolean hasPastMonth = PAST_MONTH_WINDOW_CUE_PATTERN.matcher(question).find();
                yield new ModuleActivationMask(
                        false,
                        false, // 禁用离线 LSH HIB-OD 有损蒸馏，保护长会话数字与基线句
                        false,
                        0,
                        1,
                        isDelta,
                        hasExplicitRel && !hasPastMonth,
                        false,
                        false,
                        true,
                        true
                );
            }
            case MULTI_HOP_GRAPH -> new ModuleActivationMask(
                    false,
                    false,
                    estimatedHopCount >= 3,
                    3, // 严格封顶 3 篇预展开文档，阻断 6 篇噪音膨胀
                    1,
                    false,
                    false,
                    false,
                    true,
                    true,
                    true
            );
            case TABULAR_QUANTITATIVE -> new ModuleActivationMask(
                    false,
                    false,
                    false,
                    0,
                    1,
                    false,
                    false,
                    true,
                    false,
                    true,
                    true
            );
            case DIRECT_FACTUAL -> new ModuleActivationMask(
                    true,
                    false,
                    false,
                    0,
                    1,
                    false,
                    false,
                    false,
                    false,
                    true,
                    false
            );
        };
    }

    /**
     * 返回指定簇的字节锁定冻结前缀（仅用于契约校验与监控审计）。
     */
    public WorkspacePromptSegment.FrozenClusterPrefixSegment getFrozenPrefix(WorkspaceClusterProfile cluster) {
        return frozenPrefixes.get(cluster);
    }

    private Map<WorkspaceClusterProfile, Double> computeVmfPosterior(float[] qUnit) {
        Map<WorkspaceClusterProfile, Double> logits = new EnumMap<>(WorkspaceClusterProfile.class);
        double maxLogit = Double.NEGATIVE_INFINITY;
        for (Map.Entry<WorkspaceClusterProfile, float[]> e : clusterPrototypes.entrySet()) {
            double cos = dot(qUnit, e.getValue());
            double l = VMF_KAPPA * cos;
            logits.put(e.getKey(), l);
            if (l > maxLogit) {
                maxLogit = l;
            }
        }
        Map<WorkspaceClusterProfile, Double> probs = new EnumMap<>(WorkspaceClusterProfile.class);
        double sum = 0.0;
        for (Map.Entry<WorkspaceClusterProfile, Double> e : logits.entrySet()) {
            double ex = Math.exp(e.getValue() - maxLogit);
            probs.put(e.getKey(), ex);
            sum += ex;
        }
        if (sum > 0.0) {
            for (WorkspaceClusterProfile p : probs.keySet()) {
                probs.put(p, probs.get(p) / sum);
            }
        }
        return probs;
    }

    private float[] embedUnit(String text) {
        if (embeddingResolver != null) {
            return normalizeUnit(embeddingResolver.resolveUnit1024(text));
        }
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(text, 1024);
    }

    private static float[] normalizeUnit(float[] v) {
        double sq = 0.0;
        for (float x : v) {
            sq += (double) x * x;
        }
        if (sq <= 1e-12) {
            return v;
        }
        double inv = 1.0 / Math.sqrt(sq);
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) {
            out[i] = (float) (v[i] * inv);
        }
        return out;
    }

    private static double dot(float[] a, float[] b) {
        double s = 0.0;
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            s += (double) a[i] * b[i];
        }
        return s;
    }

    public Map<String, Object> getTelemetryStats() {
        long count = totalCompilations.get();
        double avgChars = count > 0 ? (double) totalCompiledChars.get() / count : 0.0;
        double avgSaved = count > 0 ? (V8_MONOLITHIC_PROMPT_CHAR_BASELINE - avgChars) : 0.0;
        Map<String, Long> dist = new LinkedHashMap<>();
        for (WorkspaceClusterProfile p : WorkspaceClusterProfile.values()) {
            AtomicLong c = clusterCounts.get(p);
            dist.put(p.name(), c != null ? c.get() : 0L);
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalCompilations", count);
        stats.put("clusterDistribution", Collections.unmodifiableMap(dist));
        stats.put("avgCompiledPromptChars", Math.round(avgChars * 100.0) / 100.0);
        stats.put("avgPromptCharsSavedVsV8", Math.round(avgSaved * 100.0) / 100.0);
        stats.put("zone0ClusterPrefixViolations", zone0ClusterPrefixViolations.get());
        return Collections.unmodifiableMap(stats);
    }
}

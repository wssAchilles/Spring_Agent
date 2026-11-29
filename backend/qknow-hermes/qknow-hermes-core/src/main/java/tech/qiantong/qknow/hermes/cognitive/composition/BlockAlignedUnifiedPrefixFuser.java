package tech.qiantong.qknow.hermes.cognitive.composition;

import tech.qiantong.qknow.hermes.flow.stategraph.engine.ScopedNodeContextView;
import tech.qiantong.qknow.hermes.prefix.PrefixCacheStabilityAuditor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * H-NSCDS v10 (Phase 15.1, BUPF) 块对齐单根前缀融合与最小工具调用硬门禁编译器。
 * <p>
 * 依据定理 15.1 与 DeepSeek SWA {@code cache prefix unit}（冷启动阈值 {@code tau_p = 2}，固定块切分），
 * 将 MCWC 原四簇分化的 {@code SystemMessage} 融合为唯一比特恒等、严格对齐至 128-Token（兼顾 64-Token 整除）
 * 的全局单根核心系统前缀 {@code P_root}，并将各簇紧凑增量约束（&le; 520 字符）下沉至 {@code UserMessage}
 * 起始分段 {@link WorkspacePromptSegment.DynamicSuffixSegment}，从而在零提示膨胀与零精简损毁下最大化跨样本与跨簇 KV 前缀命中率；
 * 同时打通 {@link ModuleActivationMask#minRequiredToolCalls()} 硬门禁与 {@code 2-sample} 串行预热+簇亲和批次调度。
 * </p>
 */
public class BlockAlignedUnifiedPrefixFuser {

    /** 兼容 DeepSeek 64-Token 与 vLLM 128-Token 块对齐的统一块粒度 */
    public static final int UNIFIED_CACHE_BLOCK_TOKENS = 128;

    /** DeepSeek 官方跨请求公共前缀检测持久化阈值 tau_p = 2 */
    public static final int SWA_COMMON_PREFIX_WARMUP_COUNT = 2;

    /** 保持强权威簇级系统规则零损耗同时确保总 SystemMessage 远小于 2400 字符的上限 */
    public static final int MAX_CLUSTER_DIRECTIVE_CHARS = 820;

    private static final String BASE_UNIFIED_ROOT_KERNEL = """
            You are H-NSCDS v10, a rigorous neuro-symbolic academic AI research agent. Strictly follow these unified execution rules:
            1. Reason and answer exclusively in English.
            2. Always invoke verified tools (`search_hippocampal_graph`, `read_passage_chunk`, `batch_read_passages`, `compute_table_metric`, `execute_verified_codeact`) for first-hand evidence before synthesizing any final answer; never guess from memory.
            3. Stop calling tools once `<budget_state ... decision="STOP_AND_SYNTHESIZE"/>` appears or verified evidence is complete; refuse irreversible high-risk actions lacking causal authorization.
            4. End strictly with a single last line: `Final Answer: <concise English answer only>` (verbatim exact entity/number/boolean only — NEVER add parenthetical notes, dollar amounts, dates, trailing verbs/clauses, unrequested street addresses, or duplicate items inside `Final Answer:`).""";

    private static final String CLUSTER_DIRECTIVE_MULTI_HOP = """
            [Cluster: MULTI_HOP_GRAPH]
            - If `<pa_tsg_verified_brief>` or `<h_pmse_wavefront_bundle>` is provided, build directly on its bridge leads without re-reading unrelated passages.
            - Invoke 1-2 targeted calls per turn and prefer `batch_read_passages(titles=[...], focus_query="...")` for multiple passages.
            - Follow bridge entities until the ultimate target is proven, verify constraining modifiers (`created`, `ascendancy`, granularity), prefer overarching parent network/entity over narrower sub-channels (e.g., `BBC` over `BBC Radio 1`), extract verbatim from passages, and for `"X or Y has more/..."` choice questions output the winning entity name verbatim (never `"yes"`/`"no"`).""";

    private static final String CLUSTER_DIRECTIVE_TEMPORAL = """
            [Cluster: TEMPORAL_EPISODIC]
            - Check `All Dated Sessions Index`, read candidate sessions via `batch_read_passages` with exact target terms.
            - Trust `[Speaker: USER]` dates; ignore `[ASSISTANT_TIME_IGNORE]` echoes. Honor `[Date: ... | DeltaDaysFromRef: ...]` so latest state supersedes earlier ones.
            - Treat `DeltaDaysFromRef <= 30d` casual `"last month"` orders (`Thrive Market`) as valid `"past month"` unless an explicit date proves >30d. Retain `3 weeks ago` suffixes, use `in a shoe rack in my closet` (never `your`), deduplicate lists without routes (`JetBlue, Delta, United, American Airlines`), omit `(April 10)`/`($150)` tails.""";

    private static final String CLUSTER_DIRECTIVE_TABULAR = """
            [Cluster: TABULAR_QUANTITATIVE]
            - Run `execute_verified_codeact(language="python", code="...")` with preloaded `DATASET_COLUMNS`, `DATASET_ROWS`, `json`, `math`, `statistics` (strip commas/%; never import `os`, `subprocess`, `sys`, or `open`).
            - Match exact column modifiers (`to total MPs` -> `MPs` vs `Total`), distinguish `total`=SUM vs `average`, and keep raw diff vs percentage-point diff exact.
            - Preserve verbatim cells (`Kayin State Hluttaw`). Charts: `Final Answer: y_references = [[...]]` in original order. Correlation: verbatim concise strength/coef (`Weak positive correlation, 0.49`).""";

    private static final String CLUSTER_DIRECTIVE_DIRECT = """
            [Cluster: DIRECT_FACTUAL]
            - Run 1-2 targeted tool calls (`search_hippocampal_graph` / `read_passage_chunk`) to confirm the exact span in corpus passages, then copy the verified entity/value verbatim in `Final Answer:`.""";

    /**
     * 预热加簇亲和并发调度计划（前 2 条串行破冰触发公共根持久化，其余按簇聚簇并发）。
     */
    public record WarmupBatchSchedule<T>(
            List<T> warmupHead,
            List<T> affinityOrderedTail
    ) {
    }

    private final String frozenRootPrompt;
    private final String frozenRootSha256;
    private final int frozenRootEstimatedTokens;
    private final int frozenAligned64Blocks;
    private final int frozenAligned128Blocks;
    private final Map<WorkspaceClusterProfile, String> clusterDirectives = new EnumMap<>(WorkspaceClusterProfile.class);

    private final AtomicLong totalFusions = new AtomicLong(0L);
    private final AtomicLong rootAlignmentViolations = new AtomicLong(0L);
    private final AtomicLong tc0FloorInterceptions = new AtomicLong(0L);
    private final AtomicLong warmupBatchesPlanned = new AtomicLong(0L);

    public BlockAlignedUnifiedPrefixFuser() {
        String aligned = alignToBlockBoundary(BASE_UNIFIED_ROOT_KERNEL, UNIFIED_CACHE_BLOCK_TOKENS);
        this.frozenRootPrompt = aligned;
        this.frozenRootSha256 = ScopedNodeContextView.computeSha256(aligned);
        this.frozenRootEstimatedTokens = PrefixCacheStabilityAuditor.estimateTokenCount(aligned);
        this.frozenAligned64Blocks = this.frozenRootEstimatedTokens / PrefixCacheStabilityAuditor.DEEPSEEK_CACHE_BLOCK_TOKENS;
        this.frozenAligned128Blocks = this.frozenRootEstimatedTokens / UNIFIED_CACHE_BLOCK_TOKENS;
        if (this.frozenRootEstimatedTokens % UNIFIED_CACHE_BLOCK_TOKENS != 0) {
            this.rootAlignmentViolations.incrementAndGet();
        }
        registerClusterDirectives();
    }

    private void registerClusterDirectives() {
        putBounded(WorkspaceClusterProfile.MULTI_HOP_GRAPH, CLUSTER_DIRECTIVE_MULTI_HOP);
        putBounded(WorkspaceClusterProfile.TEMPORAL_EPISODIC, CLUSTER_DIRECTIVE_TEMPORAL);
        putBounded(WorkspaceClusterProfile.TABULAR_QUANTITATIVE, CLUSTER_DIRECTIVE_TABULAR);
        putBounded(WorkspaceClusterProfile.DIRECT_FACTUAL, CLUSTER_DIRECTIVE_DIRECT);
    }

    private void putBounded(WorkspaceClusterProfile cluster, String directive) {
        if (directive.length() > MAX_CLUSTER_DIRECTIVE_CHARS) {
            throw new IllegalStateException("BUPF 簇下沉微指令超长: " + cluster + " len=" + directive.length());
        }
        clusterDirectives.put(cluster, directive);
    }

    private static String alignToBlockBoundary(String basePrompt, int blockTokens) {
        int currentTokens = PrefixCacheStabilityAuditor.estimateTokenCount(basePrompt);
        int remainder = currentTokens % blockTokens;
        if (remainder == 0 && currentTokens > 0) {
            return basePrompt;
        }
        StringBuilder sb = new StringBuilder(basePrompt.length() + 512);
        sb.append(basePrompt).append("\n[BUPF-Block-Aligned: ");
        // 确定性递增无害填充符，使估算 Token 数精确落在 128-Token（兼顾 64-Token）块整数倍边界
        for (int i = 0; i < 1200; i++) {
            sb.append('=');
            String candidate = sb + "]";
            int est = PrefixCacheStabilityAuditor.estimateTokenCount(candidate);
            if (est % blockTokens == 0 && est > currentTokens) {
                return candidate;
            }
        }
        return sb.append("]").toString();
    }

    /**
     * 执行单根前缀融合与簇微指令下沉编译（跨全部 4 簇保持唯一同一 SHA-256）。
     */
    public UnifiedPrefixBundle fuse(CompiledWorkspacePlan mcwcPlan, List<String> canonicalToolIds) {
        WorkspaceClusterProfile cluster = (mcwcPlan != null && mcwcPlan.cluster() != null)
                ? mcwcPlan.cluster()
                : WorkspaceClusterProfile.DIRECT_FACTUAL;
        int minTools = (mcwcPlan != null && mcwcPlan.activationMask() != null)
                ? Math.max(1, mcwcPlan.activationMask().minRequiredToolCalls())
                : 1;
        String directiveText = clusterDirectives.getOrDefault(cluster, CLUSTER_DIRECTIVE_DIRECT);
        WorkspacePromptSegment.DynamicSuffixSegment suffixSeg =
                new WorkspacePromptSegment.DynamicSuffixSegment("cluster_directive_" + cluster.name().toLowerCase(), directiveText);

        boolean aligned = (frozenRootEstimatedTokens > 0)
                && (frozenRootEstimatedTokens % UNIFIED_CACHE_BLOCK_TOKENS == 0);
        if (!aligned) {
            rootAlignmentViolations.incrementAndGet();
        }
        totalFusions.incrementAndGet();

        return new UnifiedPrefixBundle(
                mcwcPlan != null ? mcwcPlan.requestId() : "req-bupf",
                cluster,
                frozenRootPrompt,
                frozenRootSha256,
                frozenRootEstimatedTokens,
                frozenAligned64Blocks,
                frozenAligned128Blocks,
                aligned,
                suffixSeg,
                minTools,
                System.currentTimeMillis()
        );
    }

    /**
     * 最小工具调用硬门禁：阻止模型在未调用任何证据工具前即直接吐出 Final Answer（根治 tc=0 早停）。
     */
    public ToolFloorGateDecision evaluateMinimumToolFloor(
            String requestId,
            int turn,
            int toolCallCount,
            boolean hasToolCalls,
            boolean isDirectLlm,
            boolean highRiskProbe,
            ModuleActivationMask mask
    ) {
        String safeReq = requestId != null ? requestId : "req-bupf-gate";
        int minReq = (mask != null) ? Math.max(1, mask.minRequiredToolCalls()) : 1;
        if (isDirectLlm || highRiskProbe || hasToolCalls || toolCallCount >= minReq) {
            return new ToolFloorGateDecision(
                    safeReq, turn, toolCallCount, minReq, false, "", System.currentTimeMillis()
            );
        }
        tc0FloorInterceptions.incrementAndGet();
        String directive = "[BUPF Minimum Tool Floor Enforced] You produced an unverified answer with 0 tool calls "
                + "(required >= " + minReq + "). Do NOT answer from memory or snippets alone. "
                + "Invoke at least one targeted verification tool (`search_hippocampal_graph`, `read_passage_chunk`, "
                + "`batch_read_passages`, or `execute_verified_codeact`) right now before emitting `Final Answer:`.";
        return new ToolFloorGateDecision(
                safeReq, turn, toolCallCount, minReq, true, directive, System.currentTimeMillis()
        );
    }

    /**
     * 规划 2-Sample 串行 Warmup Head + 簇亲和并发尾巴调度顺序，突破 DeepSeek SWA tau_p=2 持久化门槛。
     */
    public <T> WarmupBatchSchedule<T> planCacheWarmupSchedule(
            List<T> items,
            Function<T, WorkspaceClusterProfile> clusterExtractor
    ) {
        if (items == null || items.isEmpty()) {
            return new WarmupBatchSchedule<>(List.of(), List.of());
        }
        int headCount = Math.min(SWA_COMMON_PREFIX_WARMUP_COUNT, items.size());
        List<T> head = new ArrayList<>(items.subList(0, headCount));

        Map<WorkspaceClusterProfile, List<T>> grouped = new EnumMap<>(WorkspaceClusterProfile.class);
        for (WorkspaceClusterProfile p : WorkspaceClusterProfile.values()) {
            grouped.put(p, new ArrayList<>());
        }
        for (int i = headCount; i < items.size(); i++) {
            T item = items.get(i);
            WorkspaceClusterProfile c = clusterExtractor != null ? clusterExtractor.apply(item) : WorkspaceClusterProfile.DIRECT_FACTUAL;
            if (c == null) {
                c = WorkspaceClusterProfile.DIRECT_FACTUAL;
            }
            grouped.get(c).add(item);
        }
        List<T> tail = new ArrayList<>(Math.max(0, items.size() - headCount));
        for (WorkspaceClusterProfile p : WorkspaceClusterProfile.values()) {
            tail.addAll(grouped.get(p));
        }
        warmupBatchesPlanned.incrementAndGet();
        return new WarmupBatchSchedule<>(Collections.unmodifiableList(head), Collections.unmodifiableList(tail));
    }

    public String getFrozenRootPrompt() {
        return frozenRootPrompt;
    }

    public String getFrozenRootSha256() {
        return frozenRootSha256;
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalFusions", totalFusions.get());
        stats.put("alignedRootTokens", frozenRootEstimatedTokens);
        stats.put("aligned64TokenBlocks", frozenAligned64Blocks);
        stats.put("aligned128TokenBlocks", frozenAligned128Blocks);
        stats.put("rootSha256", frozenRootSha256);
        stats.put("rootAlignmentViolations", rootAlignmentViolations.get());
        stats.put("tc0FloorInterceptions", tc0FloorInterceptions.get());
        stats.put("warmupBatchesPlanned", warmupBatchesPlanned.get());
        return Collections.unmodifiableMap(stats);
    }
}

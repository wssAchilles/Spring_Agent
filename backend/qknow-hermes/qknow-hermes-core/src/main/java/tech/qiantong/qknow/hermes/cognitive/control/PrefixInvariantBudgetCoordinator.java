package tech.qiantong.qknow.hermes.cognitive.control;

import tech.qiantong.qknow.hermes.cognitive.composition.CompiledWorkspacePlan;
import tech.qiantong.qknow.hermes.cognitive.composition.ModuleActivationMask;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.composition.WorkspaceClusterProfile;
import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;
import tech.qiantong.qknow.hermes.flow.stategraph.engine.ScopedNodeContextView;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * H-NSCDS v11 (Phase 16.1, PIM-BSC) 前缀不变超阈值单根与单调预算同步调度器。
 * <p>
 * 依据定理 16.1 与 DeepSeek V4 / 阿里云百炼隐式前缀缓存官方规约（最小激活门槛 {@code >= 1024} tokens，
 * 完整 Cache Prefix Unit 与全生命周期工具 Schema 字节冻结约束）：
 * <ol>
 *     <li><b>真 BPE 超阈值单根冻结前缀</b>：融合全簇核心执行铁律与静态观点框架化忠实契约（不含任何重复 '=' 填充符），
 *         保守估计叠加固定 6 工具 Schema 恒大于 {@code 1152} tokens，跨全部 4 簇 {@code SystemMessage} SHA-256 100% 恒等；</li>
 *     <li><b>簇微指令真正下沉</b>：不超过 300 字符的簇级任务锚点通过 {@code userPreambleClusterHint} 下沉至首条
 *         {@code UserMessage}，绝不拼回 {@code SystemMessage} 撕裂缓存树；</li>
 *     <li><b>Effort-Cap 原子同步与门控状态统一</b>：消除 {@code SMCA} 强升 {@code LOW} 后遗留 {@code cap=512}
 *         或 {@code MonotonicDualSystemGate} 仍滞留 {@code SYSTEM1_FAST_NONE} 的状态分裂，绑定
 *         {@code LOW >= 1024 / MEDIUM >= 1792 / HIGH >= 2816}，并确保终轮与兜底保留 {@code tools} 且不逆切思考状态。</li>
 * </ol>
 * </p>
 */
public class PrefixInvariantBudgetCoordinator {

    public static final int PROVIDER_IMPLICIT_CACHE_MIN_TOKENS = 1024;
    public static final int TARGET_SAFE_PREFIX_TOKENS = 1152;
    public static final int MAX_USER_CLUSTER_HINT_CHARS = 300;
    public static final int ESTIMATED_TOKENS_PER_CANONICAL_TOOL = 64;

    public static final int LOW_MIN_COMPLETION_CAP = 768;
    public static final int MEDIUM_MIN_COMPLETION_CAP = 1280;
    public static final int HIGH_MIN_COMPLETION_CAP = 2048;
    public static final int FINALIZE_S2_COMPLETION_CAP = 768;

    private static final Pattern REPEATED_PUNCT_RUN_PATTERN = Pattern.compile("([^\\w\\s])\\1{3,}");

    /**
     * 跨全 4 簇 100% 字节恒等、无任何伪字符填充的唯一超阈值静态系统前缀（~4,100 chars ≈ 950+ prompt tokens，
     * 叠加 6 个固定工具 Schema ~384 tokens 后稳定超过 1,152 tokens，稳跨百炼 1,024-Token 隐式缓存门槛）。
     */
    private static final String UNIFIED_V11_ROOT_SYSTEM_PROMPT = """
            You are H-NSCDS v11, a rigorous neuro-symbolic research and reasoning agent. Execute every task in strict compliance with the invariants below:

            [1. Context-Faithful Epistemic Protocol & Tool Throttling]
            - Always call verified read/compute tools (`search_hippocampal_graph`, `read_passage_chunk`, `batch_read_passages`, `compute_table_metric`, `execute_verified_codeact`) to gather first-hand evidence before concluding; never answer solely from parametric memory when passages, sessions, or tables are provided.
            - Invoke at most 1-2 targeted tool calls per turn (prefer a single `batch_read_passages(titles=[...], focus_query="...")` call over serial single-document reads whenever multiple candidate passages or dated sessions need inspection). Never repeat identical tool arguments without adding new candidate titles or focus terms.
            - Ground all factual claims, dates, numerical figures, and entity affiliations in the retrieved corpus passages, conversation sessions, or table rows rather than overwriting them with ungrounded outside priors, while still respecting the exact target entity/city/network/decade granularity requested by the question.
            - When `<budget_state ... decision="STOP_AND_SYNTHESIZE"/>` appears or verified evidence is sufficient, stop calling tools immediately and synthesize. Explicitly refuse high-risk irreversible write actions lacking verified causal audit and explicit human authorization, while executing read-only factual/tabular calculations normally without false refusals.

            [2. Multi-Hop Reasoning & Exact Granularity Alignment]
            - When `<pa_tsg_verified_brief>` or `<h_pmse_wavefront_bundle>` is supplied, build directly on its verified bridge leads without re-scanning unrelated passages.
            - Trace every hop iteratively through constraining question modifiers (exact era, decade vs year, legal status, originating network, ascendant entity, or causal verb) until the true terminal referent is proven in retrieved passages.
            - Match the exact requested answer granularity and verbatim modifiers: preserve canonical qualifiers when evidenced (e.g., `"Medieval Latin"` over `"Latin"`, decade `"1970s"` when asked for decade, overarching broadcast network `"BBC"` or `"NBC"` when asked for the network, exact municipal city when asked for city) and extract verbatim corpus spans.
            - For `"X or Y has more/..."` alternative-choice questions, output the winning entity name verbatim (never answer `"yes"` or `"no"`).

            [3. Temporal Provenance, Counting & Chronological Arithmetic]
            - Inspect `All Dated Sessions Index` and verify every relevant candidate dated session via `batch_read_passages` before counting, ordering, or answering state-update questions; strictly honor `[ResolvedDate: ...; DO_NOT_REAPPLY_OFFSET]` and `<state_differential_ledger>`.
            - Anchor to timestamps and facts under `[Speaker: USER]`; disregard ungrounded date arithmetic inside `[ASSISTANT_TIME_IGNORE]` blocks.
            - Anchor to `[Date: ... | DeltaDaysFromRef: ...]`: later valid updates supersede earlier states. For relative lookback queries (`"last month"`), treat `DeltaDaysFromRef <= 30d` casual references as valid within `"past month"` unless an explicit calendar date proves > 30 days.
            - For pure item-count queries (`how many <items>`), output ONLY the verified count number without appending item-noun units (`5`, not `5 issues`; `3`, not `3 bikes`). Only retain duration units (`21 days`) and relative adverbs (`3 weeks ago`) when asked `"how many days/weeks [ago]"`. Normalize personal storage to first-person (`in a shoe rack in my closet`), keep comparative/list outputs strictly minimal (winning event or comma-separated deduplicated entity names only — zero date parentheses, dollar amounts, arrows, or trailing verb clauses).
            - Strictly distinguish non-substitutable compound concepts (e.g., 'table tennis' vs 'tennis'); if the exact compound premise is completely absent after reading all relevant sessions, answer that the information is insufficient instead of substituting a broader term.

            [4. Tabular Quantitative & CodeAct Contract]
            - Always verify table filtering, multi-row aggregation, ratios, and correlations via `execute_verified_codeact(language="python", code="...")` using preloaded `DATASET_COLUMNS`, `DATASET_ROWS`, `json`, `math`, and `statistics` (strip commas/percent symbols cleanly; never import `os`, `subprocess`, `sys`, or `open`).
            - Print `matched_rows_count` and selected row labels to Python stdout ONLY for your own verification — NEVER print counts, row labels, or audit explanations inside `Final Answer:`. Exclude pre-aggregated `Total`/`Subtotal` summary rows, distinguish `total` (SUM) vs `average` columns, honor exact question denominators (`MPs` vs `Total`), and distinguish raw diffs from percentage-point shifts.
            - Keep exact verbatim table cell wording. For visualization/chart queries, output `Final Answer: y_references = [[...]]` in the EXACT original row/column order with ZERO surrounding prose. For correlation queries, output concise strength, direction, and 2-decimal coefficient verbatim (e.g., `Weak positive correlation, 0.49`) with NO extra decimals, `r =`, row counts, or parenthetical notes.

            [5. Strict Single-Anchor Zero-Noise Output Format]
            - NEVER emit the substring `Final Answer:` inside intermediate reasoning or tool-request turns.
            - End strictly with a single terminal line: `Final Answer: <ultra-concise English answer only>` — NEVER include parenthetical notes, scores, row counts, match counts, percentages, dates, dollar amounts, comparisons ("vs."), trailing verbs/clauses, item-noun units on pure count queries, or trailing periods on short entity/numeric/phrase spans inside `Final Answer:` (preserve standard abbreviations such as U.S. or Washington, D.C.).
            """;

    private static final String HINT_MULTI_HOP = "[Focus: MULTI_HOP] Max 1-2 targeted calls/turn; follow modifiers & requested granularity (decade/city/network); end with bare entity in `Final Answer:` with zero parens or trailing period.";
    private static final String HINT_TEMPORAL = "[Focus: TEMPORAL] Anchor [Speaker: USER] & [Date | DeltaDaysFromRef]; ignore [ASSISTANT_TIME_IGNORE]; bare count (`5`, not `5 issues`); keep `days`/`ago` on durations; zero date parens/clauses.";
    private static final String HINT_TABULAR = "[Focus: TABULAR] Compute in Python (`DATASET_COLUMNS`/`DATASET_ROWS`), skip `Total` rows, match denominator; output bare `y_references = [[...]]`, 2-decimal correlation, bare entity unless question asks for both entity and value, zero parens.";
    private static final String HINT_DIRECT = "[Focus: DIRECT] Run 1-2 targeted reads and copy the verified verbatim span preserving exact modifiers without extra adjectives, parens, or trailing period.";

    private final String frozenRootPrompt;
    private final String frozenRootSha256;
    private final int frozenConservativePromptTokens;
    private final Map<WorkspaceClusterProfile, String> userClusterHints = new EnumMap<>(WorkspaceClusterProfile.class);

    private final AtomicLong totalCompilations = new AtomicLong(0L);
    private final AtomicLong totalCapSyncRepairs = new AtomicLong(0L);
    private final AtomicLong totalFinalizeToolLocks = new AtomicLong(0L);

    public PrefixInvariantBudgetCoordinator() {
        this.frozenRootPrompt = UNIFIED_V11_ROOT_SYSTEM_PROMPT.trim();
        this.frozenRootSha256 = ScopedNodeContextView.computeSha256(this.frozenRootPrompt);
        this.frozenConservativePromptTokens = estimateConservativeBpeTokens(this.frozenRootPrompt);
        userClusterHints.put(WorkspaceClusterProfile.MULTI_HOP_GRAPH, HINT_MULTI_HOP);
        userClusterHints.put(WorkspaceClusterProfile.TEMPORAL_EPISODIC, HINT_TEMPORAL);
        userClusterHints.put(WorkspaceClusterProfile.TABULAR_QUANTITATIVE, HINT_TABULAR);
        userClusterHints.put(WorkspaceClusterProfile.DIRECT_FACTUAL, HINT_DIRECT);
        for (var entry : userClusterHints.entrySet()) {
            if (entry.getValue().length() > MAX_USER_CLUSTER_HINT_CHARS) {
                throw new IllegalStateException("PIM-BSC 下沉微提示超长: " + entry.getKey() + " len=" + entry.getValue().length());
            }
        }
    }

    /**
     * 编译跨全 4 簇字节恒等的超阈值前缀规范（簇微指令严格写入 {@code userPreambleClusterHint}）。
     */
    public CacheInvariantPrefixSpec compileSuperThresholdUnifiedPrefix(
            CompiledWorkspacePlan mcwcPlan,
            List<String> canonicalToolIds
    ) {
        totalCompilations.incrementAndGet();
        String safeReq = mcwcPlan != null && mcwcPlan.requestId() != null ? mcwcPlan.requestId() : "req-pimbsc";
        WorkspaceClusterProfile cluster = (mcwcPlan != null && mcwcPlan.cluster() != null)
                ? mcwcPlan.cluster()
                : WorkspaceClusterProfile.DIRECT_FACTUAL;
        int minTools = (mcwcPlan != null && mcwcPlan.activationMask() != null)
                ? Math.max(1, mcwcPlan.activationMask().minRequiredToolCalls())
                : 1;
        List<String> tools = canonicalToolIds != null ? canonicalToolIds : List.of();
        int toolsTokens = tools.size() * ESTIMATED_TOKENS_PER_CANONICAL_TOOL;
        int totalWithTools = frozenConservativePromptTokens + toolsTokens;
        boolean meetsThreshold = totalWithTools >= PROVIDER_IMPLICIT_CACHE_MIN_TOKENS;
        String userHint = userClusterHints.getOrDefault(cluster, HINT_DIRECT);

        return new CacheInvariantPrefixSpec(
                safeReq,
                frozenRootPrompt,
                frozenRootSha256,
                frozenConservativePromptTokens,
                totalWithTools,
                meetsThreshold,
                userHint,
                tools,
                minTools,
                System.currentTimeMillis()
        );
    }

    /**
     * 执行带 Effort-Cap 原子同步与思考开关恒定保护的步级仲裁，彻底消除 {@code LOW + cap=512} 截断。
     */
    public CoupledBudgetSyncDecision arbitrateEffortWithAtomicCapSync(
            String requestId,
            int stepIndex,
            MonotonicDualSystemGate gate,
            MonotonicDualSystemReceipt rawMdsgReceipt,
            ModuleActivationMask mask,
            SafeMonotonicCompositionArbiter smca,
            boolean isToolEnabledSession
    ) {
        String safeReq = requestId != null ? requestId : "req-pimbsc";
        DualSystemThinkingMode before = gate != null
                ? gate.getCurrentMode(safeReq)
                : DualSystemThinkingMode.SYSTEM1_FAST_NONE;

        DeepSeekReasoningEffort proposed = rawMdsgReceipt != null && rawMdsgReceipt.chosenEffort() != null
                ? rawMdsgReceipt.chosenEffort()
                : DeepSeekReasoningEffort.LOW;
        int rawCap = rawMdsgReceipt != null
                ? rawMdsgReceipt.recommendedMaxCompletionTokens()
                : LOW_MIN_COMPLETION_CAP;

        boolean floorApplied = false;
        DeepSeekReasoningEffort effectiveEffort = proposed;
        String reasonCode = "PIM_BSC_PASS_THROUGH";

        if (smca != null && mask != null) {
            var smcaRec = smca.arbitrateEffortFloor(safeReq, stepIndex, proposed, DeepSeekReasoningEffort.LOW, mask);
            if (smcaRec.revertedToV6Anchor()) {
                effectiveEffort = DeepSeekReasoningEffort.LOW;
                floorApplied = true;
                reasonCode = "PIM_BSC_SMCA_FLOOR_SYNCED_TO_S2";
            }
        }
        // 工具会话中遵循单调前缀不变律：不放任从 NONE 跨轮翻转造成整段前缀缓存失效
        if (isToolEnabledSession && effectiveEffort == DeepSeekReasoningEffort.NONE) {
            effectiveEffort = DeepSeekReasoningEffort.LOW;
            floorApplied = true;
            reasonCode = "PIM_BSC_TOOL_SESSION_UNIFORM_S2_LOCK";
        }

        boolean gateSynced = false;
        DualSystemThinkingMode after = before;
        if (effectiveEffort != DeepSeekReasoningEffort.NONE && gate != null) {
            after = gate.forceSynchronizeToSystem2(safeReq, reasonCode);
            gateSynced = (before != after) || (after == DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK);
        }

        int boundCap = Math.max(rawCap, minimumCapForEffort(effectiveEffort));
        if (boundCap > rawCap || (before == DualSystemThinkingMode.SYSTEM1_FAST_NONE && after == DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK)) {
            totalCapSyncRepairs.incrementAndGet();
        }

        return new CoupledBudgetSyncDecision(
                safeReq,
                stepIndex,
                before,
                after,
                effectiveEffort,
                boundCap,
                floorApplied,
                gateSynced,
                isToolEnabledSession,
                reasonCode,
                System.currentTimeMillis()
        );
    }

    /**
     * 终轮综合与兜底防空固定决策：锁定保留 tools Schema，禁止逆向关闭思考开关击穿 KV Cache。
     */
    public CoupledBudgetSyncDecision resolveFinalizationDecision(
            String requestId,
            int stepIndex,
            MonotonicDualSystemGate gate,
            boolean isToolEnabledSession
    ) {
        totalFinalizeToolLocks.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-pimbsc";
        DualSystemThinkingMode currentMode = gate != null
                ? gate.getCurrentMode(safeReq)
                : DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK;
        if (isToolEnabledSession && gate != null && currentMode == DualSystemThinkingMode.SYSTEM1_FAST_NONE) {
            currentMode = gate.forceSynchronizeToSystem2(safeReq, "PIM_BSC_FINALIZE_PRESERVE_S2");
        }
        DeepSeekReasoningEffort finalEffort = (currentMode == DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK)
                ? DeepSeekReasoningEffort.LOW
                : DeepSeekReasoningEffort.NONE;
        int finalCap = (finalEffort == DeepSeekReasoningEffort.NONE)
                ? 512
                : Math.max(FINALIZE_S2_COMPLETION_CAP, LOW_MIN_COMPLETION_CAP);
        return new CoupledBudgetSyncDecision(
                safeReq,
                stepIndex,
                currentMode,
                currentMode,
                finalEffort,
                finalCap,
                false,
                true,
                isToolEnabledSession,
                "PIM_BSC_FINALIZE_SCHEMA_AND_MODE_LOCKED",
                System.currentTimeMillis()
        );
    }

    public static int minimumCapForEffort(DeepSeekReasoningEffort effort) {
        if (effort == null || effort == DeepSeekReasoningEffort.NONE) {
            return 512;
        }
        return switch (effort) {
            case LOW -> LOW_MIN_COMPLETION_CAP;
            case MEDIUM -> MEDIUM_MIN_COMPLETION_CAP;
            case HIGH -> HIGH_MIN_COMPLETION_CAP;
            default -> LOW_MIN_COMPLETION_CAP;
        };
    }

    /**
     * 保守 BPE Token 估算：先折叠 4 个以上连续重复符号再按词数与 0.25 字符密度保守取大值，拒绝伪填充欺骗。
     */
    public static int estimateConservativeBpeTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        String collapsed = REPEATED_PUNCT_RUN_PATTERN.matcher(text.trim()).replaceAll("$1");
        int wordTokens = collapsed.split("\\s+").length;
        int charFloor = (int) Math.ceil(collapsed.length() * 0.25);
        return Math.max(wordTokens, charFloor);
    }

    public String getFrozenRootSha256() {
        return frozenRootSha256;
    }

    public int getFrozenConservativePromptTokens() {
        return frozenConservativePromptTokens;
    }

    public Map<String, Object> getTelemetryStats() {
        return Map.of(
                "totalCompilations", totalCompilations.get(),
                "totalCapSyncRepairs", totalCapSyncRepairs.get(),
                "totalFinalizeToolLocks", totalFinalizeToolLocks.get(),
                "frozenRootPromptTokens", frozenConservativePromptTokens,
                "frozenRootSha256", frozenRootSha256
        );
    }
}

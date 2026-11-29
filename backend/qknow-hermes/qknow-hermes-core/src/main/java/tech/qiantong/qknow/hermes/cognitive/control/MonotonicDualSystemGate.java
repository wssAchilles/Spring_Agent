package tech.qiantong.qknow.hermes.cognitive.control;

import tech.qiantong.qknow.hermes.cognitive.projection.AnswerSurfaceContract;
import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 不可逆单调双系统思考门控引擎（Phase 12.1 M-DSG，定理 1）。
 * <p>
 * 严格遵循 DeepSeek / 百炼多轮对话思考模式不可逆单调协议（允许 {@code NONE -> NONE -> LOW/MEDIUM}，
 * 全会话至多升档 1 次，严禁 {@code LOW+ -> NONE} 回退）：
 * <ol>
 *     <li>在 {@link DualSystemThinkingMode#SYSTEM1_FAST_NONE} 状态下，利用定理 1 最优停时期权阈值
 *         {@code theta_t = c_t + Phi_{t+1}} 抑制首轮确定性纯检索步骤的过度思考锁定，释放 {@code NONE (cap=512)}；</li>
 *     <li>当且仅当命中不可逆升档条件（非只读/CodeAct/综合阶段、发生过拒答/错误、ESCF 竞争风险越界、
 *         低竞争余弦边际或快步配额耗尽、思考价值越过期权边界）时原子切换为 {@link DualSystemThinkingMode#SYSTEM2_DELIBERATE_THINK}；</li>
 *     <li>一旦锁定为 {@code SYSTEM2_DELIBERATE_THINK}，后续全流程无缝委托给 {@link StepComputePolicy#decideStepEffortV6Damped}，
 *         且始终以 {@code sessionThinkingAlreadyActive = true} 保底 {@code LOW+}。</li>
 * </ol>
 * </p>
 */
public class MonotonicDualSystemGate {

    private static final int S1_NONE_COMPLETION_CAP = 512;
    public static final int S2_FINALIZATION_COMPLETION_CAP = 768;

    private static final class RequestDualSystemState {
        DualSystemThinkingMode mode = DualSystemThinkingMode.SYSTEM1_FAST_NONE;
        int escalationCount = 0;
        int s1Steps = 0;
        int s2Steps = 0;
        final List<MonotonicDualSystemReceipt> receipts = new ArrayList<>();
    }

    private final Map<String, RequestDualSystemState> stateByRequest = new ConcurrentHashMap<>();
    private final AtomicLong totalDecisions = new AtomicLong(0L);
    private final AtomicLong totalS1NoneSteps = new AtomicLong(0L);
    private final AtomicLong totalS2ThinkSteps = new AtomicLong(0L);
    private final AtomicLong totalIrreversibleEscalations = new AtomicLong(0L);
    private final AtomicLong totalFinalizationEscalations = new AtomicLong(0L);
    private final AtomicLong totalFinalizationDowngradesPrevented = new AtomicLong(0L);
    private final AtomicLong monotonicityViolations = new AtomicLong(0L);

    /**
     * 执行单步不可逆双系统思考裁决。
     */
    public MonotonicDualSystemReceipt decideStep(
            String requestId,
            int stepIndex,
            float[] queryUnit1024,
            MonotonicDualSystemSignal signal,
            List<float[]> historicalWindow,
            StepComputePolicy stepComputePolicy
    ) {
        MonotonicDualSystemSignal safeSignal = Objects.requireNonNull(signal, "MonotonicDualSystemSignal 不能为空");
        StepComputePolicy safePolicy = stepComputePolicy != null ? stepComputePolicy : new StepComputePolicy();
        String safeReq = normalizeReqId(requestId);
        RequestDualSystemState state = stateByRequest.computeIfAbsent(safeReq, k -> new RequestDualSystemState());

        EpistemicDampingSignal dampingSig = safeSignal.dampingSignal();
        StepManifoldDifficultySignal manifoldSig = dampingSig.manifoldSignal();
        CognitiveStepPhase safePhase = manifoldSig.phase();

        double sphericalVar = StepComputePolicy.computeSphericalVariance(manifoldSig.topKCandidateVectors());
        double marginRisk = Math.max(0.0, Math.min(1.0,
                1.0 - (safeSignal.minCandidateMargin() / 0.12)));
        double priorRejectPenalty = manifoldSig.priorRejectCount() > 0
                ? Math.min(0.45, 0.25 * manifoldSig.priorRejectCount())
                : 0.0;
        double estimatedDeltaR = clamp01(
                0.38 * safeSignal.escfRiskScore()
                        + 0.24 * sphericalVar
                        + 0.20 * marginRisk
                        + 0.18 * manifoldSig.specRiskScore()
                        + priorRejectPenalty
        );

        int remainingFastSteps = Math.max(0,
                safeSignal.maxS1FastSteps() - safeSignal.s1FastStepsElapsed() - 1);
        double stepCostC = MonotonicDualSystemSignal.DEFAULT_STEP_THINK_COST_C;
        double continuationOptionPhi = remainingFastSteps * stepCostC * (1.0 - 0.60 * safeSignal.escfRiskScore());
        double theta = clamp01(stepCostC + continuationOptionPhi);

        synchronized (state) {
            DualSystemThinkingMode modeBefore = state.mode;
            totalDecisions.incrementAndGet();

            if (modeBefore == DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK) {
                EpistemicDampedComputeReceipt damped = safePolicy.decideStepEffortV6Damped(
                        safeReq, stepIndex, true, queryUnit1024, dampingSig, historicalWindow
                );
                DeepSeekReasoningEffort effort = damped.baseReceipt().chosenEffort();
                if (!effort.thinkingEnabled()) {
                    effort = DeepSeekReasoningEffort.LOW;
                }
                state.s2Steps++;
                totalS2ThinkSteps.incrementAndGet();
                MonotonicDualSystemReceipt receipt = new MonotonicDualSystemReceipt(
                        safeReq,
                        stepIndex,
                        DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                        DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                        estimatedDeltaR,
                        theta,
                        false,
                        "LOCKED_SYSTEM2_ABSORBING",
                        effort,
                        damped.recommendedMaxCompletionTokens(),
                        true,
                        damped,
                        System.currentTimeMillis()
                );
                state.receipts.add(receipt);
                return receipt;
            }

            // 当前处于 SYSTEM1_FAST_NONE，依次检验是否命中不可逆升档硬边界或越过定理 1 期权阈值
            String triggerCode = detectEscalationTrigger(
                    safeSignal, safePhase, manifoldSig, sphericalVar, estimatedDeltaR, theta);

            if (triggerCode == null) {
                state.s1Steps++;
                totalS1NoneSteps.incrementAndGet();
                MonotonicDualSystemReceipt receipt = new MonotonicDualSystemReceipt(
                        safeReq,
                        stepIndex,
                        DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                        DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                        estimatedDeltaR,
                        theta,
                        false,
                        "STAY_S1_FAST_NONE",
                        DeepSeekReasoningEffort.NONE,
                        S1_NONE_COMPLETION_CAP,
                        true,
                        null,
                        System.currentTimeMillis()
                );
                state.receipts.add(receipt);
                return receipt;
            }

            // 触发不可逆单调升档：切换为 SYSTEM2_DELIBERATE_THINK 并委托 ED-SCR 分配 {LOW, MEDIUM, HIGH}
            state.mode = DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK;
            state.escalationCount++;
            state.s2Steps++;
            totalIrreversibleEscalations.incrementAndGet();
            totalS2ThinkSteps.incrementAndGet();

            EpistemicDampedComputeReceipt damped = safePolicy.decideStepEffortV6Damped(
                    safeReq, stepIndex, true, queryUnit1024, dampingSig, historicalWindow
            );
            DeepSeekReasoningEffort effort = damped.baseReceipt().chosenEffort();
            if (!effort.thinkingEnabled()) {
                effort = DeepSeekReasoningEffort.LOW;
            }

            MonotonicDualSystemReceipt receipt = new MonotonicDualSystemReceipt(
                    safeReq,
                    stepIndex,
                    DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                    DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                    estimatedDeltaR,
                    theta,
                    true,
                    triggerCode,
                    effort,
                    damped.recommendedMaxCompletionTokens(),
                    true,
                    damped,
                    System.currentTimeMillis()
            );
            state.receipts.add(receipt);
            return receipt;
        }
    }

    /**
     * Phase 21 (PIC-SE) 统一单步裁决：锁定 S2 态后委托 {@link StepComputePolicy#decideStepEffortV16Unified}
     * 进行纯检索早阻尼与紧致预算控制（768 / 1280 / 2048）。
     */
    public MonotonicDualSystemReceipt decideStepV16Unified(
            String requestId,
            int stepIndex,
            float[] queryUnit1024,
            MonotonicDualSystemSignal signal,
            List<float[]> historicalWindow,
            StepComputePolicy stepComputePolicy,
            StepComputePolicy.CompactRetrievalComputeConfig compactConfig
    ) {
        MonotonicDualSystemSignal safeSignal = Objects.requireNonNull(signal, "MonotonicDualSystemSignal 不能为空");
        StepComputePolicy safePolicy = stepComputePolicy != null ? stepComputePolicy : new StepComputePolicy();
        StepComputePolicy.CompactRetrievalComputeConfig cfg = compactConfig != null
                ? compactConfig : StepComputePolicy.CompactRetrievalComputeConfig.defaults();
        String safeReq = normalizeReqId(requestId);
        RequestDualSystemState state = stateByRequest.computeIfAbsent(safeReq, k -> new RequestDualSystemState());

        EpistemicDampingSignal dampingSig = safeSignal.dampingSignal();
        StepManifoldDifficultySignal manifoldSig = dampingSig.manifoldSignal();
        CognitiveStepPhase safePhase = manifoldSig.phase();

        double sphericalVar = StepComputePolicy.computeSphericalVariance(manifoldSig.topKCandidateVectors());
        double marginRisk = Math.max(0.0, Math.min(1.0,
                1.0 - (safeSignal.minCandidateMargin() / 0.12)));
        double priorRejectPenalty = manifoldSig.priorRejectCount() > 0
                ? Math.min(0.45, 0.25 * manifoldSig.priorRejectCount())
                : 0.0;
        double estimatedDeltaR = clamp01(
                0.38 * safeSignal.escfRiskScore()
                        + 0.24 * sphericalVar
                        + 0.20 * marginRisk
                        + 0.18 * manifoldSig.specRiskScore()
                        + priorRejectPenalty
        );

        int remainingFastSteps = Math.max(0,
                safeSignal.maxS1FastSteps() - safeSignal.s1FastStepsElapsed() - 1);
        double stepCostC = MonotonicDualSystemSignal.DEFAULT_STEP_THINK_COST_C;
        double continuationOptionPhi = remainingFastSteps * stepCostC * (1.0 - 0.60 * safeSignal.escfRiskScore());
        double theta = clamp01(stepCostC + continuationOptionPhi);

        synchronized (state) {
            DualSystemThinkingMode modeBefore = state.mode;
            totalDecisions.incrementAndGet();

            if (modeBefore == DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK) {
                EpistemicDampedComputeReceipt damped = safePolicy.decideStepEffortV16Unified(
                        safeReq, stepIndex, true, queryUnit1024, dampingSig, historicalWindow, cfg
                );
                DeepSeekReasoningEffort effort = damped.baseReceipt().chosenEffort();
                if (!effort.thinkingEnabled()) {
                    effort = DeepSeekReasoningEffort.LOW;
                }
                state.s2Steps++;
                totalS2ThinkSteps.incrementAndGet();
                MonotonicDualSystemReceipt receipt = new MonotonicDualSystemReceipt(
                        safeReq,
                        stepIndex,
                        DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                        DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                        estimatedDeltaR,
                        theta,
                        false,
                        "LOCKED_SYSTEM2_V16_COMPACT",
                        effort,
                        damped.recommendedMaxCompletionTokens(),
                        true,
                        damped,
                        System.currentTimeMillis()
                );
                state.receipts.add(receipt);
                return receipt;
            }

            String triggerCode = detectEscalationTrigger(
                    safeSignal, safePhase, manifoldSig, sphericalVar, estimatedDeltaR, theta);

            if (triggerCode == null) {
                state.s1Steps++;
                totalS1NoneSteps.incrementAndGet();
                MonotonicDualSystemReceipt receipt = new MonotonicDualSystemReceipt(
                        safeReq,
                        stepIndex,
                        DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                        DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                        estimatedDeltaR,
                        theta,
                        false,
                        "STAY_S1_FAST_NONE",
                        DeepSeekReasoningEffort.NONE,
                        S1_NONE_COMPLETION_CAP,
                        true,
                        null,
                        System.currentTimeMillis()
                );
                state.receipts.add(receipt);
                return receipt;
            }

            state.mode = DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK;
            state.escalationCount++;
            state.s2Steps++;
            totalIrreversibleEscalations.incrementAndGet();
            totalS2ThinkSteps.incrementAndGet();

            EpistemicDampedComputeReceipt damped = safePolicy.decideStepEffortV16Unified(
                    safeReq, stepIndex, true, queryUnit1024, dampingSig, historicalWindow, cfg
            );
            DeepSeekReasoningEffort effort = damped.baseReceipt().chosenEffort();
            if (!effort.thinkingEnabled()) {
                effort = DeepSeekReasoningEffort.LOW;
            }

            MonotonicDualSystemReceipt receipt = new MonotonicDualSystemReceipt(
                    safeReq,
                    stepIndex,
                    DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                    DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                    estimatedDeltaR,
                    theta,
                    true,
                    triggerCode,
                    effort,
                    damped.recommendedMaxCompletionTokens(),
                    true,
                    damped,
                    System.currentTimeMillis()
            );
            state.receipts.add(receipt);
            return receipt;
        }
    }

    /**
     * Phase 13.2 (FASAP) 新增：终局防 {@code NONE} 坍缩与单调不可逆保底门控。
     * <p>
     * 严格遵守 DeepSeek / 百炼多轮单调思考协议：
     * 1) 若当前已锁定 {@code SYSTEM2_DELIBERATE_THINK}，严禁反向回退 {@code NONE}，锁定返回 {@code LOW (cap=768)}；
     * 2) 若当前仍处 {@code SYSTEM1_FAST_NONE} 且样本具备复杂表层契约或未闭合风险，执行唯一一次不可逆升档 {@code NONE -> LOW}；
     * 3) 仅简单单步直出允许保持 {@code NONE}。
     * </p>
     */
    public MonotonicDualSystemReceipt decideFinalizationStep(
            String requestId,
            int stepIndex,
            float[] queryUnit1024,
            AnswerSurfaceContract surfaceContract,
            MonotonicDualSystemSignal signal,
            StepComputePolicy stepComputePolicy
    ) {
        String safeReq = normalizeReqId(requestId);
        RequestDualSystemState state = stateByRequest.computeIfAbsent(safeReq, k -> new RequestDualSystemState());
        boolean requireThink = (surfaceContract != null && surfaceContract.requireFinalThinkVerification())
                || (signal != null && signal.escfEscalationRequired());
        double estRisk = signal != null ? clamp01(signal.escfRiskScore()) : (requireThink ? 0.45 : 0.10);

        synchronized (state) {
            totalDecisions.incrementAndGet();
            if (state.mode == DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK) {
                totalS2ThinkSteps.incrementAndGet();
                totalFinalizationDowngradesPrevented.incrementAndGet();
                MonotonicDualSystemReceipt rec = new MonotonicDualSystemReceipt(
                        safeReq,
                        stepIndex,
                        DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                        DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                        estRisk,
                        0.20,
                        false,
                        "FINALIZATION_LOCKED_SYSTEM2_PRESERVED",
                        DeepSeekReasoningEffort.LOW,
                        S2_FINALIZATION_COMPLETION_CAP,
                        true,
                        null,
                        System.currentTimeMillis()
                );
                state.s2Steps++;
                state.receipts.add(rec);
                return rec;
            }

            if (requireThink) {
                state.mode = DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK;
                state.escalationCount++;
                state.s2Steps++;
                totalIrreversibleEscalations.incrementAndGet();
                totalS2ThinkSteps.incrementAndGet();
                totalFinalizationEscalations.incrementAndGet();
                MonotonicDualSystemReceipt rec = new MonotonicDualSystemReceipt(
                        safeReq,
                        stepIndex,
                        DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                        DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                        estRisk,
                        0.20,
                        true,
                        "FINALIZATION_ANTI_COLLAPSE_ESCALATION",
                        DeepSeekReasoningEffort.LOW,
                        S2_FINALIZATION_COMPLETION_CAP,
                        true,
                        null,
                        System.currentTimeMillis()
                );
                state.receipts.add(rec);
                return rec;
            }

            state.s1Steps++;
            totalS1NoneSteps.incrementAndGet();
            MonotonicDualSystemReceipt rec = new MonotonicDualSystemReceipt(
                    safeReq,
                    stepIndex,
                    DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                    DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                    estRisk,
                    0.50,
                    false,
                    "FINALIZATION_SIMPLE_S1_ALLOW",
                    DeepSeekReasoningEffort.NONE,
                    S1_NONE_COMPLETION_CAP,
                    true,
                    null,
                    System.currentTimeMillis()
            );
            state.receipts.add(rec);
            return rec;
        }
    }

    private static String detectEscalationTrigger(
            MonotonicDualSystemSignal signal,
            CognitiveStepPhase safePhase,
            StepManifoldDifficultySignal manifoldSig,
            double sphericalVar,
            double estimatedDeltaR,
            double theta
    ) {
        if (!safePhase.noneEffortEligible()) {
            return "ESCALATE_PHASE_" + safePhase.name();
        }
        if (!signal.simpleReadOnlyTurn()) {
            return "ESCALATE_NON_READONLY_TURN";
        }
        if (manifoldSig.priorRejectCount() >= 1) {
            return "ESCALATE_PRIOR_REJECT_OR_ERROR";
        }
        if (signal.escfEscalationRequired()) {
            return "ESCALATE_ESCF_CONFLICT_OR_SLOT_DEFECT";
        }
        if (signal.minCandidateMargin() < MonotonicDualSystemSignal.DEFAULT_COMPETING_MARGIN_DELTA) {
            return "ESCALATE_LOW_COSINE_MARGIN";
        }
        if (signal.s1FastStepsElapsed() >= signal.maxS1FastSteps()) {
            return "ESCALATE_S1_QUOTA_EXHAUSTED";
        }
        if (manifoldSig.specRiskScore() >= 0.45 && sphericalVar >= 0.42) {
            return "ESCALATE_HIGH_SPEC_SPHERICAL_RISK";
        }
        if (estimatedDeltaR > theta) {
            return "ESCALATE_THEOREM1_OPTION_BOUNDARY";
        }
        return null;
    }

    /**
     * Phase 16.1 (PIM-BSC) 新增：将外部 SMCA 算力地板干预原子同步至内部双系统状态机，
     * 防止状态机滞留 {@code SYSTEM1_FAST_NONE} 而输出 {@code LOW + cap=512} 的状态分裂缺陷。
     */
    public DualSystemThinkingMode forceSynchronizeToSystem2(String requestId, String reason) {
        String safeReq = normalizeReqId(requestId);
        RequestDualSystemState state = stateByRequest.computeIfAbsent(safeReq, k -> new RequestDualSystemState());
        synchronized (state) {
            if (state.mode == DualSystemThinkingMode.SYSTEM1_FAST_NONE) {
                state.mode = DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK;
                state.escalationCount++;
                totalIrreversibleEscalations.incrementAndGet();
            }
            return state.mode;
        }
    }

    public DualSystemThinkingMode getCurrentMode(String requestId) {
        RequestDualSystemState state = stateByRequest.get(normalizeReqId(requestId));
        if (state == null) {
            return DualSystemThinkingMode.SYSTEM1_FAST_NONE;
        }
        synchronized (state) {
            return state.mode;
        }
    }

    public int getEscalationCount(String requestId) {
        RequestDualSystemState state = stateByRequest.get(normalizeReqId(requestId));
        if (state == null) {
            return 0;
        }
        synchronized (state) {
            return state.escalationCount;
        }
    }

    public List<MonotonicDualSystemReceipt> getReceipts(String requestId) {
        RequestDualSystemState state = stateByRequest.get(normalizeReqId(requestId));
        if (state == null) {
            return List.of();
        }
        synchronized (state) {
            return Collections.unmodifiableList(new ArrayList<>(state.receipts));
        }
    }

    public void clearRequest(String requestId) {
        if (requestId != null && !requestId.isBlank()) {
            stateByRequest.remove(normalizeReqId(requestId));
        }
    }

    public Map<String, Object> getTelemetryStats() {
        long decisions = totalDecisions.get();
        long s1Steps = totalS1NoneSteps.get();
        double s1Ratio = decisions > 0 ? (double) s1Steps / decisions : 0.0;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalDecisions", decisions);
        map.put("totalS1NoneSteps", s1Steps);
        map.put("totalS2ThinkSteps", totalS2ThinkSteps.get());
        map.put("totalIrreversibleEscalations", totalIrreversibleEscalations.get());
        map.put("totalFinalizationEscalations", totalFinalizationEscalations.get());
        map.put("totalFinalizationDowngradesPrevented", totalFinalizationDowngradesPrevented.get());
        map.put("monotonicityViolations", monotonicityViolations.get());
        map.put("s1FastRatio", Math.round(s1Ratio * 10000.0) / 10000.0);
        return Collections.unmodifiableMap(map);
    }

    private static String normalizeReqId(String requestId) {
        return (requestId == null || requestId.isBlank()) ? "req-mdsg" : requestId.trim();
    }

    private static double clamp01(double v) {
        return Double.isNaN(v) ? 0.0 : Math.max(0.0, Math.min(1.0, v));
    }
}

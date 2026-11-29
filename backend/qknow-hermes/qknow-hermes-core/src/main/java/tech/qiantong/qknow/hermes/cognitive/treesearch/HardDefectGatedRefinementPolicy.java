package tech.qiantong.qknow.hermes.cognitive.treesearch;

import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 硬缺陷零废跑前置门控与恢复路由策略（Phase 21 LV-NSE，定理 21.2）。
 * <p>
 * 核心机制：
 * 1. 仅当存在客观硬缺陷指标（硬失败、FRSV 硬违约、ESCF 目标缺陷、缺失必选 CodeAct、先验劫持、
 *    日期/单位精确性缺陷、合理性疑义拒答、过早单轮多文档停机或低一致性评分）时，才准许触发精炼；
 * 2. 当模型至少执行过 1 次工具调用（如单次 {@code batch_read_passages} 已读齐上下文）且无任何客观硬缺陷时，
 *    确定性拦截单纯由向量余弦漂移触发的伪警报，彻底消除 62%–70% 必被 {@code sycophancy_rejected} 丢弃的废跑；
 * 3. 若命中先验劫持（{@code priorHijackDetected}），直接路由至单轮闭世界恢复（{@code ONE_SHOT_CLOSED_WORLD}, {@code MEDIUM / 1280}），
 *    彻底废除 {@code QIC -> DHV-Prior-Purge -> CW-ESA} 三级串行 {@code HIGH} 思考套娃。
 * </p>
 */
public class HardDefectGatedRefinementPolicy {

    public static final double CONSISTENCY_HARD_FLOOR = 0.52;
    public static final double COSINE_DRIFT_WARN_THRESH = 0.68;
    public static final double ZERO_TOOL_COSINE_DRIFT_THRESH = 0.85;

    /**
     * 前置硬缺陷门控评估输入信号。
     */
    public record PreRefinementDefectSignal(
            String requestId,
            int toolCallCount,
            int distinctPassagesRead,
            boolean hardFailureDetected,
            boolean specHardViolation,
            boolean escfObjectiveDefect,
            boolean missingRequiredCodeAct,
            boolean priorHijackDetected,
            boolean bareMonthPrecisionDefect,
            boolean schemaUnitDefect,
            boolean suspiciousAbstain,
            boolean prematureMultiDocStop,
            double consistencyScore,
            double cosineDriftSquared
    ) {
        public PreRefinementDefectSignal {
            requestId = requestId != null ? requestId : "";
            toolCallCount = Math.max(0, toolCallCount);
            distinctPassagesRead = Math.max(0, distinctPassagesRead);
        }
    }

    /**
     * 门控裁决结果与有界恢复路由不可变凭单。
     */
    public record PreRefinementGateReceipt(
            String requestId,
            boolean refinementAllowed,
            boolean hasObjectiveHardDefect,
            boolean blockedSycophanticCosineDrift,
            RecoveryRoute recommendedRoute,
            DeepSeekReasoningEffort repairEffort,
            int repairMaxCompletionTokens,
            String reasonCode,
            long decidedAtMs
    ) {
        public enum RecoveryRoute {
            NONE,
            SINGLE_STEP_REPAIR,
            ONE_SHOT_CLOSED_WORLD
        }

        public PreRefinementGateReceipt {
            requestId = requestId != null ? requestId : "";
            recommendedRoute = recommendedRoute != null ? recommendedRoute : RecoveryRoute.NONE;
            repairEffort = repairEffort != null ? repairEffort : DeepSeekReasoningEffort.MEDIUM;
            reasonCode = reasonCode != null ? reasonCode : "";
        }
    }

    private final AtomicLong totalEvaluations = new AtomicLong(0L);
    private final AtomicLong totalAllowed = new AtomicLong(0L);
    private final AtomicLong totalBlockedSycophanticDrift = new AtomicLong(0L);
    private final AtomicLong totalOneShotClosedWorldRoutes = new AtomicLong(0L);
    private final AtomicLong totalSingleStepRepairRoutes = new AtomicLong(0L);

    /**
     * 依据客观硬缺陷不变量裁决是否允许进入精炼，并签发最小必要预算与单轮有界路由。
     */
    public PreRefinementGateReceipt evaluatePreRefinementGate(PreRefinementDefectSignal signal) {
        totalEvaluations.incrementAndGet();
        long now = System.currentTimeMillis();
        if (signal == null) {
            return new PreRefinementGateReceipt(
                    "req-hdg", false, false, false,
                    PreRefinementGateReceipt.RecoveryRoute.NONE,
                    DeepSeekReasoningEffort.LOW, 768,
                    "HDG_NULL_SIGNAL", now
            );
        }

        boolean effectiveAbstain = signal.suspiciousAbstain() && signal.toolCallCount() <= 6;
        boolean lowConsistency = signal.consistencyScore() < CONSISTENCY_HARD_FLOOR;
        boolean hasHardDefect = signal.hardFailureDetected()
                || signal.specHardViolation()
                || signal.escfObjectiveDefect()
                || signal.missingRequiredCodeAct()
                || signal.priorHijackDetected()
                || signal.bareMonthPrecisionDefect()
                || signal.schemaUnitDefect()
                || effectiveAbstain
                || signal.prematureMultiDocStop()
                || lowConsistency;

        if (!hasHardDefect) {
            if (signal.toolCallCount() >= 1) {
                boolean driftWarn = signal.cosineDriftSquared() >= COSINE_DRIFT_WARN_THRESH;
                if (driftWarn) {
                    totalBlockedSycophanticDrift.incrementAndGet();
                }
                return new PreRefinementGateReceipt(
                        signal.requestId(),
                        false,
                        false,
                        driftWarn,
                        PreRefinementGateReceipt.RecoveryRoute.NONE,
                        DeepSeekReasoningEffort.LOW,
                        768,
                        driftWarn ? "HDG_BLOCKED_SYCOPHANTIC_COSINE_DRIFT" : "HDG_NO_OBJECTIVE_HARD_DEFECT_BYPASSED",
                        now
                );
            }
            if (signal.cosineDriftSquared() >= ZERO_TOOL_COSINE_DRIFT_THRESH) {
                totalAllowed.incrementAndGet();
                totalSingleStepRepairRoutes.incrementAndGet();
                return new PreRefinementGateReceipt(
                        signal.requestId(),
                        true,
                        false,
                        false,
                        PreRefinementGateReceipt.RecoveryRoute.SINGLE_STEP_REPAIR,
                        DeepSeekReasoningEffort.MEDIUM,
                        1280,
                        "HDG_ZERO_TOOL_SEVERE_DRIFT_REPAIR",
                        now
                );
            }
            return new PreRefinementGateReceipt(
                    signal.requestId(),
                    false,
                    false,
                    false,
                    PreRefinementGateReceipt.RecoveryRoute.NONE,
                    DeepSeekReasoningEffort.LOW,
                    768,
                    "HDG_ZERO_TOOL_NO_DEFECT_BYPASSED",
                    now
            );
        }

        totalAllowed.incrementAndGet();
        if (signal.priorHijackDetected()) {
            totalOneShotClosedWorldRoutes.incrementAndGet();
            return new PreRefinementGateReceipt(
                    signal.requestId(),
                    true,
                    true,
                    false,
                    PreRefinementGateReceipt.RecoveryRoute.ONE_SHOT_CLOSED_WORLD,
                    DeepSeekReasoningEffort.MEDIUM,
                    1280,
                    "HDG_ROUTE_ONE_SHOT_CLOSED_WORLD",
                    now
            );
        }

        totalSingleStepRepairRoutes.incrementAndGet();
        boolean highBudgetRequired = signal.hardFailureDetected() || signal.missingRequiredCodeAct();
        DeepSeekReasoningEffort repairEffort = highBudgetRequired
                ? DeepSeekReasoningEffort.HIGH
                : DeepSeekReasoningEffort.MEDIUM;
        int repairCap = highBudgetRequired ? 2048 : 1280;
        return new PreRefinementGateReceipt(
                signal.requestId(),
                true,
                true,
                false,
                PreRefinementGateReceipt.RecoveryRoute.SINGLE_STEP_REPAIR,
                repairEffort,
                repairCap,
                highBudgetRequired ? "HDG_ROUTE_SINGLE_STEP_HIGH_REPAIR" : "HDG_ROUTE_SINGLE_STEP_MEDIUM_REPAIR",
                now
        );
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalEvaluations", totalEvaluations.get());
        map.put("totalAllowed", totalAllowed.get());
        map.put("totalBlockedSycophanticDrift", totalBlockedSycophanticDrift.get());
        map.put("totalOneShotClosedWorldRoutes", totalOneShotClosedWorldRoutes.get());
        map.put("totalSingleStepRepairRoutes", totalSingleStepRepairRoutes.get());
        return Collections.unmodifiableMap(map);
    }
}

package tech.qiantong.qknow.hermes.cognitive.control;

import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;

import java.util.Objects;

/**
 * H-NSCDS v11 (Phase 16.1, PIM-BSC) 前缀不变单调预算原子同步决策凭单。
 * <p>
 * 保证每一步的思考档位 {@code effectiveEffort}、内部双系统状态 {@code modeAfter} 与
 * {@code boundMaxCompletionTokensCap} 三者原子绑定，并在终轮锁定保留工具 Schema 且禁止逆切思考模式。
 * </p>
 */
public record CoupledBudgetSyncDecision(
        String requestId,
        int stepIndex,
        DualSystemThinkingMode modeBefore,
        DualSystemThinkingMode modeAfter,
        DeepSeekReasoningEffort effectiveEffort,
        int boundMaxCompletionTokensCap,
        boolean smcaFloorApplied,
        boolean gateStateSynchronized,
        boolean preserveToolsSchemaOnFinalize,
        String reasonCode,
        long decidedAtMs
) {
    public CoupledBudgetSyncDecision {
        requestId = requestId != null ? requestId : "";
        modeBefore = Objects.requireNonNullElse(modeBefore, DualSystemThinkingMode.SYSTEM1_FAST_NONE);
        modeAfter = Objects.requireNonNullElse(modeAfter, DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK);
        effectiveEffort = Objects.requireNonNullElse(effectiveEffort, DeepSeekReasoningEffort.LOW);
        boundMaxCompletionTokensCap = Math.max(256, boundMaxCompletionTokensCap);
        reasonCode = reasonCode != null ? reasonCode : "";
    }
}

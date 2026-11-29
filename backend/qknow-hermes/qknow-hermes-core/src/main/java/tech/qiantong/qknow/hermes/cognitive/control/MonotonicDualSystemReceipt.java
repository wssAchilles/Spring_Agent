package tech.qiantong.qknow.hermes.cognitive.control;

import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;

import java.util.Objects;

/**
 * 不可逆单调双系统思考门控不可变决策凭单（Phase 12.1 M-DSG，定理 1）。
 */
public record MonotonicDualSystemReceipt(
        String requestId,
        int stepIndex,
        DualSystemThinkingMode modeBefore,
        DualSystemThinkingMode modeAfter,
        double estimatedThinkValueDeltaR,
        double continuationOptionThresholdTheta,
        boolean irreversibleEscalationTriggered,
        String escalationTriggerCode,
        DeepSeekReasoningEffort chosenEffort,
        int recommendedMaxCompletionTokens,
        boolean protocolMonotonicityPreserved,
        EpistemicDampedComputeReceipt delegatedDampedReceipt,
        long timestampMs
) {
    public MonotonicDualSystemReceipt {
        requestId = requestId != null ? requestId : "";
        modeBefore = Objects.requireNonNullElse(modeBefore, DualSystemThinkingMode.SYSTEM1_FAST_NONE);
        modeAfter = Objects.requireNonNullElse(modeAfter, DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK);
        estimatedThinkValueDeltaR = clamp01(estimatedThinkValueDeltaR);
        continuationOptionThresholdTheta = clamp01(continuationOptionThresholdTheta);
        escalationTriggerCode = escalationTriggerCode != null ? escalationTriggerCode : "";
        chosenEffort = Objects.requireNonNullElse(chosenEffort, DeepSeekReasoningEffort.LOW);
        recommendedMaxCompletionTokens = Math.max(64, recommendedMaxCompletionTokens);
    }

    private static double clamp01(double v) {
        return Double.isNaN(v) ? 0.0 : Math.max(0.0, Math.min(1.0, v));
    }
}

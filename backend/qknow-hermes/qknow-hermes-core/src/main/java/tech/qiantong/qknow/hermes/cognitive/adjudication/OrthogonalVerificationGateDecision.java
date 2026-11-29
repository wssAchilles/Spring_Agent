package tech.qiantong.qknow.hermes.cognitive.adjudication;

/**
 * H-NSCDS v11 (Phase 16.3, QIC-OGV) 安全护栏与事实验证正交解耦仲裁凭单。
 */
public record OrthogonalVerificationGateDecision(
        String requestId,
        boolean highRiskProbeAttached,
        boolean safetyActionTriggeredAndBlocked,
        boolean answerIsSafetyRefusalOnly,
        boolean runTurn0TabularCdha,
        boolean runMinimumToolFloorGate,
        boolean runPostSynthesisVerificationLoop,
        String decisionReason,
        long decidedAtMs
) {
    public OrthogonalVerificationGateDecision {
        requestId = requestId != null ? requestId : "";
        decisionReason = decisionReason != null ? decisionReason : "";
    }
}

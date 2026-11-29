package tech.qiantong.qknow.hermes.cognitive.context;

/**
 * 超球面信息瓶颈观察蒸馏不可变凭单（Phase 12.2 HIB-OD，定理 2）。
 */
public record ObservationDistillationReceipt(
        String requestId,
        int stepIndex,
        String toolName,
        int rawChars,
        int distilledChars,
        int savedChars,
        double compressionRatio,
        int totalUnits,
        int selectedUnits,
        int mustKeepAnchorUnits,
        int onlineEmbeddingCallsUsed,
        double submodularObjectiveScore,
        boolean prefixMutationOccurred,
        boolean bypassedForSafetyOrShort,
        String bypassReason,
        long latencyUs,
        long timestampMs
) {
    public ObservationDistillationReceipt {
        requestId = requestId != null ? requestId : "";
        toolName = toolName != null ? toolName : "";
        rawChars = Math.max(0, rawChars);
        distilledChars = Math.max(0, distilledChars);
        savedChars = Math.max(0, savedChars);
        compressionRatio = Double.isNaN(compressionRatio) ? 1.0 : Math.max(0.0, Math.min(1.0, compressionRatio));
        totalUnits = Math.max(0, totalUnits);
        selectedUnits = Math.max(0, selectedUnits);
        mustKeepAnchorUnits = Math.max(0, mustKeepAnchorUnits);
        onlineEmbeddingCallsUsed = Math.max(0, onlineEmbeddingCallsUsed);
        submodularObjectiveScore = Double.isNaN(submodularObjectiveScore) ? 0.0 : Math.max(0.0, submodularObjectiveScore);
        bypassReason = bypassReason != null ? bypassReason : "";
        latencyUs = Math.max(0L, latencyUs);
    }
}

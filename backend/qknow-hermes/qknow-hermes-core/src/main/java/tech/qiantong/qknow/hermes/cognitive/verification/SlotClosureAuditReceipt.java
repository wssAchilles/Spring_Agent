package tech.qiantong.qknow.hermes.cognitive.verification;

import java.util.List;

/**
 * 证据槽位完备性与竞争假设证伪审验不可变凭单（Phase 12.3 ESCF，定理 3）。
 */
public record SlotClosureAuditReceipt(
        String requestId,
        int totalSlots,
        int closedSlots,
        double closureRatio,
        double minCompetingCosineMargin,
        double bhattacharyyaThresholdDeltaStar,
        boolean bhattacharyyaTriggerActive,
        boolean objectiveDefectDetected,
        List<String> defectCodes,
        List<String> competingHypotheses,
        List<String> falsificationDirectives,
        double residualEscfRiskScore,
        boolean shouldEscalateThinking,
        boolean shouldTriggerBoundedFalsification,
        long timestampMs
) {
    public SlotClosureAuditReceipt {
        requestId = requestId != null ? requestId : "";
        totalSlots = Math.max(0, totalSlots);
        closedSlots = Math.max(0, closedSlots);
        closureRatio = clamp01(closureRatio);
        minCompetingCosineMargin = Double.isNaN(minCompetingCosineMargin)
                ? 1.0
                : Math.max(0.0, Math.min(2.0, minCompetingCosineMargin));
        bhattacharyyaThresholdDeltaStar = Double.isNaN(bhattacharyyaThresholdDeltaStar)
                ? 0.085
                : Math.max(0.0, bhattacharyyaThresholdDeltaStar);
        defectCodes = List.copyOf(defectCodes != null ? defectCodes : List.of());
        competingHypotheses = List.copyOf(competingHypotheses != null ? competingHypotheses : List.of());
        falsificationDirectives = List.copyOf(falsificationDirectives != null ? falsificationDirectives : List.of());
        residualEscfRiskScore = clamp01(residualEscfRiskScore);
    }

    private static double clamp01(double v) {
        return Double.isNaN(v) ? 0.0 : Math.max(0.0, Math.min(1.0, v));
    }
}

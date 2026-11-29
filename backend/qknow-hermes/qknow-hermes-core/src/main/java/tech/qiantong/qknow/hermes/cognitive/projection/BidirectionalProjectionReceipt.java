package tech.qiantong.qknow.hermes.cognitive.projection;

import java.util.List;
import java.util.Objects;

/**
 * H-NSCDS v11 (Phase 16.2, TGL-AP) 双向无损终态投影不可变审计凭单。
 */
public record BidirectionalProjectionReceipt(
        String requestId,
        String rawFinalSpan,
        String projectedFinalSpan,
        String repairedFullOutput,
        ProjectionRepairOperator appliedOperator,
        List<String> defectCodes,
        boolean dualGroundedInBodyAndVault,
        boolean subjectEchoInversionDetected,
        double unitSphereDriftSquared,
        String diagnosticDirective,
        long auditedAtMs
) {
    public enum ProjectionRepairOperator {
        NONE,
        LEFT_MODIFIER_RECOVERY,
        TEMPORAL_UNIT_ADVERB_RESTORE,
        SUBJECT_ECHO_SLOT_REPAIR,
        SURFACE_NOISE_CANONICALIZATION,
        CAUSAL_BOOLEAN_PREFIX_RESTORE
    }

    public BidirectionalProjectionReceipt {
        requestId = requestId != null ? requestId : "";
        rawFinalSpan = rawFinalSpan != null ? rawFinalSpan : "";
        projectedFinalSpan = projectedFinalSpan != null ? projectedFinalSpan : rawFinalSpan;
        repairedFullOutput = repairedFullOutput != null ? repairedFullOutput : "";
        appliedOperator = Objects.requireNonNullElse(appliedOperator, ProjectionRepairOperator.NONE);
        defectCodes = List.copyOf(Objects.requireNonNullElse(defectCodes, List.of()));
        diagnosticDirective = diagnosticDirective != null ? diagnosticDirective : "";
    }

    public boolean repaired() {
        return appliedOperator != ProjectionRepairOperator.NONE && !projectedFinalSpan.equals(rawFinalSpan);
    }
}

package tech.qiantong.qknow.hermes.cognitive.composition;

/**
 * H-NSCDS v9 (SMCA) 信任域单调组合裁决不可变凭单。
 */
public record CompositionArbitrationReceipt(
        String requestId,
        int stepIndex,
        InterventionKind kind,
        boolean accepted,
        boolean revertedToV6Anchor,
        String effectiveValue,
        String verdictCode,
        double fidelityCosine,
        long timestampMs
) {
}

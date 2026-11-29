package tech.qiantong.qknow.hermes.memory.multihop;

/**
 * H-PMSE 超球面分通道自适应 PPR 与波前展开不可变审计凭单（Phase 13.1 定理 13.1）。
 */
public record WavefrontExpansionReceipt(
        String requestId,
        int estimatedHops,
        int executedHops,
        int pprIterations,
        double pprResidualL1,
        int totalPassagesExpanded,
        int speculativeForkCount,
        int beamWidthCap,
        boolean datedEpisodicMode,
        boolean zone0PrefixIntact,
        long elapsedMicros,
        double maxResidualOrthogonalityGain,
        long timestampMs
) {
    public WavefrontExpansionReceipt {
        requestId = requestId != null ? requestId : "";
        estimatedHops = Math.max(1, estimatedHops);
        executedHops = Math.max(0, executedHops);
        pprIterations = Math.max(0, pprIterations);
        pprResidualL1 = Double.isNaN(pprResidualL1) ? 0.0 : Math.max(0.0, pprResidualL1);
        totalPassagesExpanded = Math.max(0, totalPassagesExpanded);
        speculativeForkCount = Math.max(0, speculativeForkCount);
        beamWidthCap = Math.max(1, beamWidthCap);
        elapsedMicros = Math.max(0L, elapsedMicros);
    }
}

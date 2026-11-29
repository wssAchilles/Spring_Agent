package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import java.util.List;

/**
 * NS-DDV 双时态差分与早跳死锁审验聚合凭单（Phase 13.3）。
 */
public record DifferentialViewAuditReceipt(
        String requestId,
        int totalFunctionalSlotsAudited,
        int stateTransitionsMaterialized,
        boolean truncationTaintDetected,
        int relativeTemporalPhrasesDeAliased,
        int doubleOffsetHazardsPrevented,
        boolean earlyHopDeadlockDetected,
        List<String> deadlockDiagnosticCodes,
        long timestampMs
) {
    public DifferentialViewAuditReceipt {
        requestId = requestId != null ? requestId : "";
        deadlockDiagnosticCodes = List.copyOf(deadlockDiagnosticCodes != null ? deadlockDiagnosticCodes : List.of());
    }
}

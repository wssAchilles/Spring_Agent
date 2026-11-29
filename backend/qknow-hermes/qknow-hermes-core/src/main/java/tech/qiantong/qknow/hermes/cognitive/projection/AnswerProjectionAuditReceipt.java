package tech.qiantong.qknow.hermes.cognitive.projection;

import java.util.List;

/**
 * FASAP 终局答案跨度对齐与无损修复审计不可变凭单（Phase 13.2 定理 13.2）。
 */
public record AnswerProjectionAuditReceipt(
        String requestId,
        AnswerSurfaceContract.SurfaceFormatMode surfaceMode,
        String rawFinalSpan,
        String projectedFinalSpan,
        String repairedFullOutput,
        boolean projectionCollapsedDetected,
        boolean deterministicRepairApplied,
        boolean requiresThinkEscalation,
        List<String> collapseDefectCodes,
        String alignmentDirective,
        double reasoningToAnswerCosine,
        long timestampMs
) {
    public AnswerProjectionAuditReceipt {
        requestId = requestId != null ? requestId : "";
        surfaceMode = surfaceMode != null ? surfaceMode : AnswerSurfaceContract.SurfaceFormatMode.CONCISE_ENTITY;
        rawFinalSpan = rawFinalSpan != null ? rawFinalSpan : "";
        projectedFinalSpan = projectedFinalSpan != null ? projectedFinalSpan : "";
        repairedFullOutput = repairedFullOutput != null ? repairedFullOutput : "";
        collapseDefectCodes = List.copyOf(collapseDefectCodes != null ? collapseDefectCodes : List.of());
        alignmentDirective = alignmentDirective != null ? alignmentDirective : "";
    }
}

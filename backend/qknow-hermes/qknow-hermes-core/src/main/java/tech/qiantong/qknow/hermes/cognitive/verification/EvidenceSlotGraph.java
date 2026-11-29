package tech.qiantong.qknow.hermes.cognitive.verification;

import java.util.List;

/**
 * Turn-0 零 LLM 编译生成的结构化证据槽位超图（Phase 12.3 ESCF，定理 3）。
 */
public record EvidenceSlotGraph(
        String requestId,
        String question,
        int estimatedHopCount,
        List<EvidenceSlotNode> slots,
        List<String> tableColumns,
        List<String> tableEntityValues,
        boolean hasAmbiguousTableDenominator,
        boolean requiresEnumerationWithCount,
        long compiledAtMs
) {
    public EvidenceSlotGraph {
        requestId = requestId != null ? requestId : "";
        question = question != null ? question : "";
        estimatedHopCount = Math.max(1, estimatedHopCount);
        slots = List.copyOf(slots != null ? slots : List.of());
        tableColumns = List.copyOf(tableColumns != null ? tableColumns : List.of());
        tableEntityValues = List.copyOf(tableEntityValues != null ? tableEntityValues : List.of());
    }
}

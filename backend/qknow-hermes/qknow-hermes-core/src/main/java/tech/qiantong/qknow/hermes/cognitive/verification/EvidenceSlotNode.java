package tech.qiantong.qknow.hermes.cognitive.verification;

import java.util.List;
import java.util.Objects;

/**
 * 结构化证据超图中的单槽位节点（Phase 12.3 ESCF，定理 3）。
 */
public record EvidenceSlotNode(
        String slotId,
        EvidenceSlotType slotType,
        String description,
        List<String> dependsOnSlotIds,
        List<String> candidateBindings,
        String boundValue,
        boolean closed,
        boolean competingConflictDetected,
        String conflictDiagnostic
) {
    public EvidenceSlotNode {
        slotId = slotId != null ? slotId : "";
        slotType = Objects.requireNonNullElse(slotType, EvidenceSlotType.TARGET_FINAL_ENTITY);
        description = description != null ? description : "";
        dependsOnSlotIds = List.copyOf(dependsOnSlotIds != null ? dependsOnSlotIds : List.of());
        candidateBindings = List.copyOf(candidateBindings != null ? candidateBindings : List.of());
        boundValue = boundValue != null ? boundValue : "";
        conflictDiagnostic = conflictDiagnostic != null ? conflictDiagnostic : "";
    }
}

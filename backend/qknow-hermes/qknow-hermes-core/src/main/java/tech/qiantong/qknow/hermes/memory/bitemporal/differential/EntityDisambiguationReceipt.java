package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import java.util.List;

/**
 * NS-DDV 超球面紧致性反事实实体消歧不可变凭单（Phase 13.3，定理 13.3 {@code beta > 2}）。
 */
public record EntityDisambiguationReceipt(
        String requestId,
        String selectedEntity,
        List<String> retainedTopCompetingEntities,
        int deterministicDedupMerges,
        double counterfactualMarginMcf,
        double symbolicWeightBeta,
        boolean ambiguityForkRequired,
        String rationale,
        long timestampMs
) {
    public EntityDisambiguationReceipt {
        requestId = requestId != null ? requestId : "";
        selectedEntity = selectedEntity != null ? selectedEntity : "";
        retainedTopCompetingEntities = List.copyOf(retainedTopCompetingEntities != null ? retainedTopCompetingEntities : List.of());
        rationale = rationale != null ? rationale : "";
    }
}

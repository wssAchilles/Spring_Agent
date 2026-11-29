package tech.qiantong.qknow.hermes.memory.multihop;

import java.util.List;
import java.util.Map;

/**
 * H-PMSE Turn-0 一次性多跳证据路径束封装（Phase 13.1）。
 */
public record MultiHopWavefrontBundle(
        List<MultiHopBridgeStep> resolvedSteps,
        List<String> expandedTitles,
        List<String> unresolvedCompetingTitles,
        Map<String, Double> passagePprScores,
        String renderedPromptBlock,
        WavefrontExpansionReceipt receipt
) {
    public MultiHopWavefrontBundle {
        resolvedSteps = List.copyOf(resolvedSteps != null ? resolvedSteps : List.of());
        expandedTitles = List.copyOf(expandedTitles != null ? expandedTitles : List.of());
        unresolvedCompetingTitles = List.copyOf(unresolvedCompetingTitles != null ? unresolvedCompetingTitles : List.of());
        passagePprScores = Map.copyOf(passagePprScores != null ? passagePprScores : Map.of());
        renderedPromptBlock = renderedPromptBlock != null ? renderedPromptBlock : "";
    }
}

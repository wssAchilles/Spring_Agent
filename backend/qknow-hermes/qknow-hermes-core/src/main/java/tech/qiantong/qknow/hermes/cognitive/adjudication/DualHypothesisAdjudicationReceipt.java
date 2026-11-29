package tech.qiantong.qknow.hermes.cognitive.adjudication;

/**
 * H-NSCDS v9 (CDHA) 反事实双假设程序化校验裁决凭单。
 */
public record DualHypothesisAdjudicationReceipt(
        String requestId,
        ConflictType conflictType,
        boolean conflictTriggered,
        String hypothesisADescription,
        String hypothesisBDescription,
        String chosenHypothesis,
        boolean corpusPriorHijackIntercepted,
        String correctiveDirective,
        double confidenceMargin,
        long timestampMs
) {
}

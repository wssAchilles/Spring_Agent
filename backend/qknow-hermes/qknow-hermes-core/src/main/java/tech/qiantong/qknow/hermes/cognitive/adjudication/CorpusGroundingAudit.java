package tech.qiantong.qknow.hermes.cognitive.adjudication;

import java.util.List;

/**
 * H-NSCDS v9 (CDHA) 封闭语料反事实字面接地与超球面校验结果。
 */
public record CorpusGroundingAudit(
        String candidateSpan,
        int exactCorpusHits,
        double maxPassageHypersphericalCosine,
        boolean parametricPriorHijackDetected,
        List<String> groundedAlternativeHints
) {
}

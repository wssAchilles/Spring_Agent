package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

/**
 * NS-DDV 单次幂等去混叠相对时间跨度记录（Phase 13.3，定理 13.3）。
 */
public record DeAliasedTemporalSpan(
        String sessionId,
        long sessionDateMs,
        long referenceNowMs,
        String rawRelativePhrase,
        long resolvedAbsoluteEpochMs,
        String resolvedIsoDate,
        long deltaDaysFromRefNow,
        boolean futurePlanProtected,
        boolean singlePassNonReentrant
) {
    public DeAliasedTemporalSpan {
        sessionId = sessionId != null ? sessionId : "";
        rawRelativePhrase = rawRelativePhrase != null ? rawRelativePhrase : "";
        resolvedIsoDate = resolvedIsoDate != null ? resolvedIsoDate : "";
    }
}

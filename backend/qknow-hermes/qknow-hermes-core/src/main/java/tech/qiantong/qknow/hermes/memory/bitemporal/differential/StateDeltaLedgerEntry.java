package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

/**
 * NS-DDV 双时态实体属性演化显式差分条目（Phase 13.3，定理 13.3）。
 * <p>
 * 强制将同一 {@code (entityKey, attrKey)} 在不同时间戳的 {@code SUPERSEDED -> ACTIVE} 快照对齐为
 * 有符号差分 {@code signedDelta = finalValue - initialValue} 与百分比变化，并保留截断污染标记。
 * </p>
 */
public record StateDeltaLedgerEntry(
        String scopeId,
        String entityKey,
        String attrKey,
        String initialFactId,
        String finalFactId,
        String initialSessionId,
        String finalSessionId,
        long initialValidFromMs,
        long finalValidFromMs,
        double initialNumericValue,
        double finalNumericValue,
        double signedDelta,
        double absoluteDelta,
        Double percentageChange,
        String unit,
        String initialVerbatimSpan,
        String finalVerbatimSpan,
        boolean truncationTainted
) {
    public StateDeltaLedgerEntry {
        scopeId = scopeId != null ? scopeId : "";
        entityKey = entityKey != null ? entityKey : "";
        attrKey = attrKey != null ? attrKey : "";
        initialFactId = initialFactId != null ? initialFactId : "";
        finalFactId = finalFactId != null ? finalFactId : "";
        initialSessionId = initialSessionId != null ? initialSessionId : "";
        finalSessionId = finalSessionId != null ? finalSessionId : "";
        unit = unit != null ? unit : "";
        initialVerbatimSpan = initialVerbatimSpan != null ? initialVerbatimSpan : "";
        finalVerbatimSpan = finalVerbatimSpan != null ? finalVerbatimSpan : "";
    }
}

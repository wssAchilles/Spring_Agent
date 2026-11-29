package tech.qiantong.qknow.hermes.cognitive.verification;

/**
 * 结构化证据槽位类型枚举（Phase 12.3 ESCF，定理 3）。
 */
public enum EvidenceSlotType {
    BRIDGE_HOP_ENTITY,
    TARGET_FINAL_ENTITY,
    TABLE_ENTITY_KEY,
    TABLE_DENOMINATOR_SCOPE,
    TABLE_FORMULA_OPERATOR,
    MULTI_SESSION_ENUMERATION,
    TEMPORAL_WINDOW_BOUND
}

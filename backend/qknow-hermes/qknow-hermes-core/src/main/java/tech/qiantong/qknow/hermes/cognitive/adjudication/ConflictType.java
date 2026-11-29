package tech.qiantong.qknow.hermes.cognitive.adjudication;

/**
 * H-NSCDS v9 (CDHA) 高冲突双假设校验场景类型枚举。
 */
public enum ConflictType {

    /** 表格同源分母、复合聚合词或绝对差 vs 份额差歧义 */
    TABULAR_DENOMINATOR_OR_AGGREGATOR,

    /** 多跳推理封闭语料与 LLM 参数先验记忆冲突（终局实体在语料中 0 命中） */
    MULTIHOP_PRIOR_VS_CORPUS,

    /** 长会话枚举计数存在未读相关会话遗漏 */
    TEMPORAL_ENUMERATION_WITNESS,

    /** 无客观高冲突签名，保持纯净主线通过 */
    NONE
}

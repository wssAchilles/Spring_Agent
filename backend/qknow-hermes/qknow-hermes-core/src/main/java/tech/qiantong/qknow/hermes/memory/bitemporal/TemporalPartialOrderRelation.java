package tech.qiantong.qknow.hermes.memory.bitemporal;

import java.util.Locale;

/**
 * H-NSCDS v15 (Phase 20, TO-PCM) 双时态海马体序数偏序关系枚举。
 * <p>
 * 用于在不改动 {@link BiTemporalHyperEdge} 13 字段签名及 HMAC 签名的前提下，
 * 将规范事件等价类之间的确定性时间偏序与演化覆写挂载至双时态记忆超图。
 * </p>
 */
public enum TemporalPartialOrderRelation {
    /** 严格前驱偏序边：前驱事件发生区间上界严格早于后继事件发生区间下界 */
    PRECEDES("TEMPORAL_PRECEDES"),
    /** 区间重叠不可比簇：两事件发生区间存在交叠，显式保留并列不可比关系 */
    CONCURRENT_WITH("TEMPORAL_CONCURRENT_WITH"),
    /** 同槽位状态演化覆写边：严格沿双时态字典序势函数上升方向连接旧态至新态 */
    SUPERSEDES("TEMPORAL_SUPERSEDES");

    public static final String TEMPORAL_META_PREFIX = "TEMPORAL_";

    private final String canonicalPredicate;

    TemporalPartialOrderRelation(String canonicalPredicate) {
        this.canonicalPredicate = canonicalPredicate;
    }

    /**
     * 获取写入 {@link BiTemporalHyperEdge} 的规范谓词标识。
     */
    public String canonicalPredicate() {
        return canonicalPredicate;
    }

    /**
     * 判断给定边谓词是否属于双时态序数元边（用于在二分图 PPR 中保持零权重扰动隔离）。
     */
    public static boolean isTemporalMetaPredicate(String predicate) {
        return predicate != null && predicate.toUpperCase(Locale.ROOT).startsWith(TEMPORAL_META_PREFIX);
    }
}

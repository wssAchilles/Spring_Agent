package tech.qiantong.qknow.hermes.cognitive.speculative;

import java.util.Locale;

/**
 * 规范化安全格投机预取键（Phase 21 LG-STP v2）。
 * <p>
 * 按只读工具家族（如 {@code PASSAGE_READ}）与规范化标题（{@code canonicalTitle}）索引，
 * 与调用方动态传入的 {@code focus_query} 参数彻底解耦，消除单读/批读参数的 100% 键失配。
 * </p>
 */
public record CanonicalPrefetchKey(
        String toolFamily,
        String canonicalTitle
) {
    public CanonicalPrefetchKey {
        toolFamily = toolFamily != null && !toolFamily.isBlank()
                ? toolFamily.trim().toUpperCase(Locale.ROOT)
                : "TOOL";
        canonicalTitle = canonicalTitle != null
                ? canonicalTitle.trim().toLowerCase(Locale.ROOT)
                : "";
    }

    /**
     * 导出确定性并发槽位键，用于 {@code ConcurrentHashMap} 原子查找与消费。
     */
    public String toSlotKey() {
        return toolFamily + "::" + canonicalTitle;
    }
}

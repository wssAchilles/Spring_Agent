package tech.qiantong.qknow.hermes.cognitive.composition;

import java.util.Objects;

/**
 * H-NSCDS v9 (MCWC) 密封指令分段契约（Java 21 {@code sealed interface}）。
 * <p>
 * 借鉴 {@code google/adk-java} {@code Instruction} 密封设计并在类型系统层面强制区分：
 * <ul>
 *     <li>{@link FrozenClusterPrefixSegment}：位于 Zone-0 首部的不可变、公共骨架置顶字节锁定前缀（保护 DeepSeek Prefix Cache）；</li>
 *     <li>{@link DynamicSuffixSegment}：后置 Append-Only 动态流形条件后缀（严禁逆向污染 Zone-0 前缀哈希）。</li>
 * </ul>
 * </p>
 */
public sealed interface WorkspacePromptSegment
        permits WorkspacePromptSegment.FrozenClusterPrefixSegment, WorkspacePromptSegment.DynamicSuffixSegment {

    String content();

    record FrozenClusterPrefixSegment(
            WorkspaceClusterProfile cluster,
            String content,
            String sha256
    ) implements WorkspacePromptSegment {
        public FrozenClusterPrefixSegment {
            Objects.requireNonNull(cluster, "cluster 不能为空");
            content = content != null ? content : "";
            sha256 = sha256 != null ? sha256 : "";
        }
    }

    record DynamicSuffixSegment(
            String tag,
            String content
    ) implements WorkspacePromptSegment {
        public DynamicSuffixSegment {
            tag = tag != null ? tag : "dynamic_suffix";
            content = content != null ? content : "";
        }
    }
}

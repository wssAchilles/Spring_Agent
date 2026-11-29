package tech.qiantong.qknow.hermes.cognitive.control;

import java.util.List;
import java.util.Objects;

/**
 * H-NSCDS v11 (Phase 16.1, PIM-BSC) 前缀门槛不变与工具链冻结规范不可变凭单。
 * <p>
 * 强制约束跨全部 4 个任务簇的 {@code unifiedRootSystemPrompt} 字节恒等且真实保守 BPE Token 数
 * 叠加固定 {@code tools} JSON Schema 严格超过云端隐式缓存门槛（1024 tokens）。
 * </p>
 */
public record CacheInvariantPrefixSpec(
        String requestId,
        String unifiedRootSystemPrompt,
        String rootPromptSha256,
        int conservativeBpeTokensPrompt,
        int conservativeBpeTokensWithTools,
        boolean meetsProviderCacheThreshold,
        String userPreambleClusterHint,
        List<String> canonicalToolOrder,
        int minRequiredToolCalls,
        long compiledAtMs
) {
    public CacheInvariantPrefixSpec {
        requestId = requestId != null ? requestId : "";
        unifiedRootSystemPrompt = unifiedRootSystemPrompt != null ? unifiedRootSystemPrompt : "";
        rootPromptSha256 = rootPromptSha256 != null ? rootPromptSha256 : "";
        userPreambleClusterHint = userPreambleClusterHint != null ? userPreambleClusterHint : "";
        canonicalToolOrder = List.copyOf(Objects.requireNonNullElse(canonicalToolOrder, List.of()));
        minRequiredToolCalls = Math.max(1, minRequiredToolCalls);
    }
}

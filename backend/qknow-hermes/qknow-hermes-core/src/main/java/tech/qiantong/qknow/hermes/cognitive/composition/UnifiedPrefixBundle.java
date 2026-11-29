package tech.qiantong.qknow.hermes.cognitive.composition;

/**
 * H-NSCDS v10 (Phase 15.1, BUPF) 块对齐单根前缀融合凭单。
 *
 * @param requestId                请求唯一标识
 * @param cluster                  任务流形原型簇
 * @param alignedRootSystemPrompt  128-Token 块对齐的跨簇唯一单根核心系统前缀
 * @param rootSha256               单根核心前缀 SHA-256 摘要
 * @param estimatedRootTokens      单根系统前缀估算 Token 数
 * @param aligned64TokenBlocks     对齐的 64-Token 块数
 * @param aligned128TokenBlocks    对齐的 128-Token 块数
 * @param exact128TokenBlockAligned 是否严格满足 128-Token 整除对齐
 * @param clusterDirectiveSuffix   下沉至 UserMessage 的簇最小特化动态后缀
 * @param minRequiredToolCalls     最小强制工具调用门槛
 * @param compiledAtMs             编译时间戳
 */
public record UnifiedPrefixBundle(
        String requestId,
        WorkspaceClusterProfile cluster,
        String alignedRootSystemPrompt,
        String rootSha256,
        int estimatedRootTokens,
        int aligned64TokenBlocks,
        int aligned128TokenBlocks,
        boolean exact128TokenBlockAligned,
        WorkspacePromptSegment.DynamicSuffixSegment clusterDirectiveSuffix,
        int minRequiredToolCalls,
        long compiledAtMs
) {

    /**
     * 返回置顶单根公共前缀与同簇强权威系统指令拼接后的完整 SystemMessage。
     */
    public String effectiveSystemPrompt() {
        if (clusterDirectiveSuffix == null || clusterDirectiveSuffix.content() == null
                || clusterDirectiveSuffix.content().isBlank()) {
            return alignedRootSystemPrompt;
        }
        return alignedRootSystemPrompt + "\n" + clusterDirectiveSuffix.content();
    }
}

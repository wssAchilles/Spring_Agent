package tech.qiantong.qknow.hermes.cognitive.composition;

import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;

/**
 * H-NSCDS v9 (MCWC) Turn-0 工作空间编译结果不可变凭单。
 */
public record CompiledWorkspacePlan(
        String requestId,
        WorkspaceClusterProfile cluster,
        WorkspacePromptSegment.FrozenClusterPrefixSegment frozenPrefix,
        int compiledPromptChars,
        double compressionRatioVsV8,
        DeepSeekReasoningEffort turn0EffortFloor,
        ModuleActivationMask activationMask,
        double clusterVmfConfidence,
        long compiledAtMs
) {
}

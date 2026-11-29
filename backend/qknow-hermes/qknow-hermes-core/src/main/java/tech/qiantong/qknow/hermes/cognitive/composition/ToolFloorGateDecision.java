package tech.qiantong.qknow.hermes.cognitive.composition;

/**
 * H-NSCDS v10 (Phase 15.1, BUPF) 最小工具调用硬门禁裁决凭单。
 *
 * @param requestId                   请求唯一标识
 * @param turn                        当前对话轮次
 * @param currentToolCallCount        累计已执行工具调用次数
 * @param minRequiredToolCalls        掩码要求的最小工具调用下限
 * @param blockedPrematureFinalization 是否阻断当前轮零工具裸答早停
 * @param mandatoryToolDirective      拦截时追加给推理模型的强制取证指令
 * @param decidedAtMs                 裁决时间戳
 */
public record ToolFloorGateDecision(
        String requestId,
        int turn,
        int currentToolCallCount,
        int minRequiredToolCalls,
        boolean blockedPrematureFinalization,
        String mandatoryToolDirective,
        long decidedAtMs
) {
}

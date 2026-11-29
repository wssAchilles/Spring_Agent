package tech.qiantong.qknow.hermes.memory.multihop;

/**
 * H-PMSE 多跳波前展开单步桥接记录（Phase 13.1 定理 13.1）。
 *
 * @param hopIndex               当前跳序号（1-based）
 * @param sourceTitle            源文档标题
 * @param bridgeEntity           提取并经原文落位检验的桥接实体/标题短语
 * @param targetTitle            展开的目标下一跳文档标题
 * @param pprScore               双通道归一化热核 PPR 得分
 * @param cosineToResidualQuery  目标段落与条件残差查询向量在 S^1023 上的余弦值
 * @param top2Margin             候选间 Top-1 / Top-2 余弦间距
 * @param forkedBranch           是否由 BridgeContractGate 触发有界投机分叉
 * @param focusedEvidenceSnippet 聚焦抽出的证据片段
 */
public record MultiHopBridgeStep(
        int hopIndex,
        String sourceTitle,
        String bridgeEntity,
        String targetTitle,
        double pprScore,
        double cosineToResidualQuery,
        double top2Margin,
        boolean forkedBranch,
        String focusedEvidenceSnippet
) {
    public MultiHopBridgeStep {
        sourceTitle = sourceTitle != null ? sourceTitle : "";
        bridgeEntity = bridgeEntity != null ? bridgeEntity : "";
        targetTitle = targetTitle != null ? targetTitle : "";
        focusedEvidenceSnippet = focusedEvidenceSnippet != null ? focusedEvidenceSnippet : "";
    }
}

package tech.qiantong.qknow.hermes.cognitive.composition;

/**
 * H-NSCDS v9 (MCWC) 任务流形簇原型枚举（K = 4）。
 * <p>
 * 依据定理 14.2，在千问 {@code text-embedding-v4} 单位超球面 S^1023 上将异构认知任务划分为
 * 4 个字节锁定簇，分别编译最小充分 Zone-0 前缀与稀疏模块激活掩码，从根源消除跨簇注意力稀释。
 * </p>
 */
public enum WorkspaceClusterProfile {

    /** 多跳实体图谱推理簇（HotpotQA / MuSiQue） */
    MULTI_HOP_GRAPH,

    /** 双时态跨会话情景记忆簇（LongMemEval） */
    TEMPORAL_EPISODIC,

    /** 结构化表格定量计算与统计绘图簇（TableBench） */
    TABULAR_QUANTITATIVE,

    /** 低复杂度单跳直答 factual 簇 */
    DIRECT_FACTUAL
}

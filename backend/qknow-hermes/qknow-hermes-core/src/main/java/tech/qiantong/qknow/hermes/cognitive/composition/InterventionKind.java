package tech.qiantong.qknow.hermes.cognitive.composition;

/**
 * H-NSCDS v9 (SMCA) 高阶模块微扰干预类型枚举。
 */
public enum InterventionKind {

    /** 算力下探至 NONE（需校验簇级 LOW 安全地板约束） */
    EFFORT_DOWNGRADE_TO_NONE,

    /** Write-Boundary 有损观察蒸馏（需校验在线 S^1023 预算与余弦保真度下界） */
    OBSERVATION_LOSSY_DISTILL,

    /** Turn-0 多跳波前预展注入（需校验预展封顶上限） */
    TURN0_WAVEFRONT_INJECT,

    /** 终局表层跨度重写（需校验无害单调保护律） */
    SURFACE_SPAN_REWRITE,

    /** BCBT 竞赛仲裁答案覆写 */
    BCBT_ANSWER_OVERRIDE
}

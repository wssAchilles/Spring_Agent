package tech.qiantong.qknow.hermes.cognitive.control;

import java.util.Objects;

/**
 * 不可逆单调双系统思考门控输入信号（Phase 12.1 M-DSG，定理 1 不可变载体）。
 * <p>
 * 联合流形难度/认知阻尼信号、ESCF 槽位闭合残差风险、S1 快步已用配额及 Top-1/Top-2 超球面余弦边际，
 * 供 {@link MonotonicDualSystemGate} 依据最优停时期权边界 {@code theta_t = c_t + Phi_{t+1}} 裁决是否从
 * {@code SYSTEM1_FAST_NONE} 不可逆升档至 {@code SYSTEM2_DELIBERATE_THINK}。
 * </p>
 */
public record MonotonicDualSystemSignal(
        EpistemicDampingSignal dampingSignal,
        double escfRiskScore,
        boolean escfEscalationRequired,
        int s1FastStepsElapsed,
        int maxS1FastSteps,
        boolean simpleReadOnlyTurn,
        double minCandidateMargin
) {
    public static final int DEFAULT_MAX_S1_FAST_STEPS = 2;
    public static final double DEFAULT_STEP_THINK_COST_C = 0.28;
    public static final double DEFAULT_COMPETING_MARGIN_DELTA = 0.08;

    public MonotonicDualSystemSignal {
        dampingSignal = Objects.requireNonNull(dampingSignal, "EpistemicDampingSignal 不能为空");
        escfRiskScore = Double.isNaN(escfRiskScore) ? 0.0 : Math.max(0.0, Math.min(1.0, escfRiskScore));
        s1FastStepsElapsed = Math.max(0, s1FastStepsElapsed);
        maxS1FastSteps = maxS1FastSteps <= 0 ? DEFAULT_MAX_S1_FAST_STEPS : maxS1FastSteps;
        minCandidateMargin = Double.isNaN(minCandidateMargin)
                ? 1.0
                : Math.max(0.0, Math.min(2.0, minCandidateMargin));
    }
}

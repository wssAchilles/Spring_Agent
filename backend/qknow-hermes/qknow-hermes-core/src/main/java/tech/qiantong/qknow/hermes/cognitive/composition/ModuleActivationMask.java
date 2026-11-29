package tech.qiantong.qknow.hermes.cognitive.composition;

/**
 * H-NSCDS v9 (MCWC) 流形条件稀疏模块激活位掩码。
 * <p>
 * 依据引理 14.1（组合干扰退化界）由 Java 21 确定性控制平面按任务流形裁决每个子机制的精确启停，
 * 杜绝 35 维开关全局无条件激活导致的非目标样本副损伤。
 * </p>
 */
public record ModuleActivationMask(
        boolean allowTurn0NoneEffort,
        boolean hibOdLossyDistillEnabled,
        boolean hPmseWavefrontEnabled,
        int maxTurn0PrefetchDocs,
        int minRequiredToolCalls,
        boolean nsDdvDiffLedgerEnabled,
        boolean nsDdvTemporalDealiasEnabled,
        boolean escfTableGuardEnabled,
        boolean escfCompetingBranchEnabled,
        boolean fasapSafeProjectionEnabled,
        boolean cdhaDualHypothesisEnabled
) {
}

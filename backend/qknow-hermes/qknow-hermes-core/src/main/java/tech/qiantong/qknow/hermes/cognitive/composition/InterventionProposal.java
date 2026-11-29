package tech.qiantong.qknow.hermes.cognitive.composition;

/**
 * H-NSCDS v9 (SMCA) 高阶模块针对 v6 安全锚点的微扰提案记录。
 */
public record InterventionProposal(
        String requestId,
        int stepIndex,
        InterventionKind kind,
        String sourceModule,
        String anchorBaselineValue,
        String proposedValue,
        double hypersphericalFidelityCosine,
        boolean dualCorpusGrounded,
        boolean objectiveDefectPresent
) {
}

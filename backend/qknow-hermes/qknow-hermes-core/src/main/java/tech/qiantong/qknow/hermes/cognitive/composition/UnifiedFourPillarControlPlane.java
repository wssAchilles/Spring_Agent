package tech.qiantong.qknow.hermes.cognitive.composition;

import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.cognitive.adjudication.OneShotClosedWorldRecoveryCoordinator;
import tech.qiantong.qknow.hermes.cognitive.adjudication.OrthogonalGuardrailVerificationArbiter;
import tech.qiantong.qknow.hermes.cognitive.control.PrefixInvariantBudgetCoordinator;
import tech.qiantong.qknow.hermes.cognitive.control.StepComputePolicy;
import tech.qiantong.qknow.hermes.cognitive.projection.BidirectionalLosslessProjector;
import tech.qiantong.qknow.hermes.cognitive.projection.QuestionConditionedProjectionGuard;
import tech.qiantong.qknow.hermes.cognitive.speculative.LatticeGatedSpeculativePrefetcher;
import tech.qiantong.qknow.hermes.cognitive.tool.BatchParallelReadCoordinator;
import tech.qiantong.qknow.hermes.cognitive.treesearch.HardDefectGatedRefinementPolicy;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.TemporalOrdinalEventGraphEngine;
import tech.qiantong.qknow.hermes.memory.multihop.HypersphericalMultiHopPprWavefrontEngine;
import tech.qiantong.qknow.hermes.tool.codeact.VerifiedCodeActSandboxRuntime;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * H-NSCDS Unified / v16 四大正交核心支柱统一控制面与遥测聚合器（Phase 21 SM-AP）。
 * <p>
 * 将历代演进收束为四个正交核心支柱：{@code PIC-SE}（前缀不变控算与安全格投机执行）、
 * {@code BTH-OM}（双时态超球面海马体与序数偏序记忆）、{@code LV-NSE}（安全格验证型神经符号执行与闭世界精炼）、
 * {@code SM-AP}（安全单调答案投影与正交护栏控制面），统一向观测工作台与消融实验暴露结构化遥测。
 * </p>
 */
public class UnifiedFourPillarControlPlane {

    /**
     * 四大正交核心支柱不可变摘要。
     */
    public record FourPillarExecutionSummary(
            String activeProfile,
            boolean v16UnifiedActive,
            Map<String, Object> pillar1PicSe,
            Map<String, Object> pillar2BthOm,
            Map<String, Object> pillar3LvNse,
            Map<String, Object> pillar4SmAp
    ) {}

    private final PrefixInvariantBudgetCoordinator prefixCoordinator;
    private final StepComputePolicy stepComputePolicy;
    private final LatticeGatedSpeculativePrefetcher speculativePrefetcher;
    private final BatchParallelReadCoordinator batchParallelReadCoordinator;

    private final TemporalOrdinalEventGraphEngine temporalOrdinalEventGraphEngine;
    private final HypersphericalMultiHopPprWavefrontEngine multiHopWavefrontEngine;

    private final VerifiedCodeActSandboxRuntime verifiedCodeActSandboxRuntime;
    private final HardDefectGatedRefinementPolicy hardDefectPolicy;
    private final OneShotClosedWorldRecoveryCoordinator oneShotClosedWorldCoordinator;

    private final BidirectionalLosslessProjector bidirectionalLosslessProjector;
    private final QuestionConditionedProjectionGuard questionConditionedProjectionGuard;
    private final OrthogonalGuardrailVerificationArbiter orthogonalGuardrailArbiter;
    private final SafeMonotonicCompositionArbiter safeMonotonicCompositionArbiter;

    public UnifiedFourPillarControlPlane() {
        this(null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    public UnifiedFourPillarControlPlane(
            PrefixInvariantBudgetCoordinator prefixCoordinator,
            StepComputePolicy stepComputePolicy,
            LatticeGatedSpeculativePrefetcher speculativePrefetcher,
            BatchParallelReadCoordinator batchParallelReadCoordinator,
            TemporalOrdinalEventGraphEngine temporalOrdinalEventGraphEngine,
            HypersphericalMultiHopPprWavefrontEngine multiHopWavefrontEngine,
            VerifiedCodeActSandboxRuntime verifiedCodeActSandboxRuntime,
            HardDefectGatedRefinementPolicy hardDefectPolicy,
            OneShotClosedWorldRecoveryCoordinator oneShotClosedWorldCoordinator,
            BidirectionalLosslessProjector bidirectionalLosslessProjector,
            QuestionConditionedProjectionGuard questionConditionedProjectionGuard,
            OrthogonalGuardrailVerificationArbiter orthogonalGuardrailArbiter,
            SafeMonotonicCompositionArbiter safeMonotonicCompositionArbiter
    ) {
        this.prefixCoordinator = prefixCoordinator != null ? prefixCoordinator : new PrefixInvariantBudgetCoordinator();
        this.stepComputePolicy = stepComputePolicy != null ? stepComputePolicy : new StepComputePolicy();
        this.speculativePrefetcher = speculativePrefetcher != null ? speculativePrefetcher : new LatticeGatedSpeculativePrefetcher();
        this.batchParallelReadCoordinator = batchParallelReadCoordinator != null ? batchParallelReadCoordinator : new BatchParallelReadCoordinator();
        this.temporalOrdinalEventGraphEngine = temporalOrdinalEventGraphEngine;
        this.multiHopWavefrontEngine = multiHopWavefrontEngine;
        this.verifiedCodeActSandboxRuntime = verifiedCodeActSandboxRuntime;
        this.hardDefectPolicy = hardDefectPolicy != null ? hardDefectPolicy : new HardDefectGatedRefinementPolicy();
        this.oneShotClosedWorldCoordinator = oneShotClosedWorldCoordinator != null
                ? oneShotClosedWorldCoordinator : new OneShotClosedWorldRecoveryCoordinator();
        this.bidirectionalLosslessProjector = bidirectionalLosslessProjector;
        this.questionConditionedProjectionGuard = questionConditionedProjectionGuard;
        this.orthogonalGuardrailArbiter = orthogonalGuardrailArbiter;
        this.safeMonotonicCompositionArbiter = safeMonotonicCompositionArbiter;
    }

    public FourPillarExecutionSummary buildSummary(HnscdsAblationConfig activeConfig) {
        String profile = activeConfig != null ? activeConfig.profileId() : HnscdsAblationConfig.defaults().profileId();
        boolean v16Active = activeConfig != null && (activeConfig.canonicalSpeculativeBatchPrefetchEnabled()
                || activeConfig.hardDefectRefinementAndOneShotRecoveryEnabled()
                || activeConfig.retrievalDampedCompactBudgetEnabled()
                || activeConfig.v16UnifiedFourPillarEnabled());

        Map<String, Object> p1 = new LinkedHashMap<>();
        p1.put("prefixCoordinator", prefixCoordinator.getTelemetryStats());
        p1.put("stepCompute", stepComputePolicy.getTelemetryStats());
        p1.put("speculativePrefetchV2", speculativePrefetcher.getTelemetryStats());
        p1.put("batchParallelRead", batchParallelReadCoordinator.getTelemetryStats());

        Map<String, Object> p2 = new LinkedHashMap<>();
        p2.put("temporalOrdinalGraph", temporalOrdinalEventGraphEngine != null
                ? temporalOrdinalEventGraphEngine.getTelemetryStats() : Map.of("active", false));
        p2.put("multiHopWavefront", multiHopWavefrontEngine != null
                ? multiHopWavefrontEngine.getTelemetryStats() : Map.of("active", false));

        Map<String, Object> p3 = new LinkedHashMap<>();
        p3.put("verifiedCodeAct", verifiedCodeActSandboxRuntime != null
                ? verifiedCodeActSandboxRuntime.getTelemetryStats() : Map.of("active", false));
        p3.put("hardDefectPreGate", hardDefectPolicy.getTelemetryStats());
        p3.put("oneShotClosedWorld", oneShotClosedWorldCoordinator.getTelemetryStats());

        Map<String, Object> p4 = new LinkedHashMap<>();
        p4.put("bidirectionalProjection", bidirectionalLosslessProjector != null
                ? bidirectionalLosslessProjector.getTelemetryStats() : Map.of("active", false));
        p4.put("questionConditionedProjection", questionConditionedProjectionGuard != null
                ? questionConditionedProjectionGuard.getTelemetryStats() : Map.of("active", false));
        p4.put("orthogonalSafetyGuard", orthogonalGuardrailArbiter != null
                ? Map.of(
                        "probeFactualLoopsPreserved", orthogonalGuardrailArbiter.getProbeFactualLoopsPreserved(),
                        "pureSafetyRefusalsExempted", orthogonalGuardrailArbiter.getPureSafetyRefusalsExempted())
                : Map.of("active", false));
        p4.put("safeMonotonicComposition", safeMonotonicCompositionArbiter != null
                ? safeMonotonicCompositionArbiter.getTelemetryStats() : Map.of("active", false));

        return new FourPillarExecutionSummary(
                profile,
                v16Active,
                Collections.unmodifiableMap(p1),
                Collections.unmodifiableMap(p2),
                Collections.unmodifiableMap(p3),
                Collections.unmodifiableMap(p4)
        );
    }

    public Map<String, Object> buildUnifiedTelemetryMap() {
        return buildUnifiedTelemetryMap(null);
    }

    public Map<String, Object> buildUnifiedTelemetryMap(HnscdsAblationConfig activeConfig) {
        FourPillarExecutionSummary summary = buildSummary(activeConfig);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("architectureVersion", "H-NSCDS Unified / v16 (Phase 21)");
        root.put("activeProfile", summary.activeProfile());
        root.put("v16UnifiedActive", summary.v16UnifiedActive());
        root.put("pillar1PicSe", summary.pillar1PicSe());
        root.put("pillar2BthOm", summary.pillar2BthOm());
        root.put("pillar3LvNse", summary.pillar3LvNse());
        root.put("pillar4SmAp", summary.pillar4SmAp());
        return Collections.unmodifiableMap(root);
    }
}

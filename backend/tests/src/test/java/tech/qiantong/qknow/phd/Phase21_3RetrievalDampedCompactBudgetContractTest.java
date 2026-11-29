package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.cognitive.composition.ManifoldConditionedWorkspaceCompiler;
import tech.qiantong.qknow.hermes.cognitive.composition.ModuleActivationMask;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.control.CognitiveStepPhase;
import tech.qiantong.qknow.hermes.cognitive.control.DualSystemThinkingMode;
import tech.qiantong.qknow.hermes.cognitive.control.EpistemicDampedComputeReceipt;
import tech.qiantong.qknow.hermes.cognitive.control.EpistemicDampingSignal;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemGate;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemReceipt;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemSignal;
import tech.qiantong.qknow.hermes.cognitive.control.PrefixInvariantBudgetCoordinator;
import tech.qiantong.qknow.hermes.cognitive.control.StepComputePolicy;
import tech.qiantong.qknow.hermes.cognitive.control.StepComputePolicy.CompactRetrievalComputeConfig;
import tech.qiantong.qknow.hermes.cognitive.control.StepEvidenceDriftTracker;
import tech.qiantong.qknow.hermes.cognitive.control.StepManifoldDifficultySignal;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;
import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;
import tech.qiantong.qknow.hermes.cognitive.supernet.HypersphericalSupernetRouter;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 21.3 (PIC-SE)：检索覆盖率阻尼紧缩预算与前缀同步安全不变量契约单测。
 */
class Phase21_3RetrievalDampedCompactBudgetContractTest {

    @Test
    void highRetrievalCoverageDampsBudgetToCompactLow768WhilePreservingHardSafetyCaps() {
        CompactRetrievalComputeConfig defaults = CompactRetrievalComputeConfig.defaults();
        assertEquals(0.62, defaults.pureRetrievalMediumFloor(), 1e-9);
        assertEquals(2, defaults.earlyDampingStartStep());
        assertEquals(768, defaults.compactLowCap());
        assertEquals(1280, defaults.compactMediumCap());
        assertEquals(2048, defaults.compactHighCap());

        StepComputePolicy policy = new StepComputePolicy();
        policy.calibrateFromDefaultMultiHopPrior();

        // 构造离散度与跳数较高（使未阻尼前 rawDifficulty >= 0.62 落入 MEDIUM），再由低新颖度触发早期阻尼降档至 LOW/768
        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(
                "Calvin Coolidge Plymouth Notch Vermont birthplace", 1024);
        float[] e1 = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(
                "Completely orthogonal statistical meteorology bulletin archive", 1024);
        float[] e2 = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(
                "Unrelated quantum electrodynamics harmonic oscillator spectrum", 1024);

        StepManifoldDifficultySignal highCoverageStep = new StepManifoldDifficultySignal(
                CognitiveStepPhase.VERIFY_SYNTHESIZE,
                List.of(e1, e2),
                0.95,
                0.95,
                4,
                0,
                false,
                0.01,
                DeepSeekReasoningEffort.HIGH,
                false
        );
        EpistemicDampingSignal lowNoveltySignal = new EpistemicDampingSignal(
                highCoverageStep, 0.02, 2, 1200L, 4800L, true
        );

        EpistemicDampedComputeReceipt compactRec = policy.decideStepEffortV16Unified(
                "req-v16-compact", 2, true, qVec, lowNoveltySignal, List.of(e1, e2), defaults
        );
        assertEquals(DeepSeekReasoningEffort.LOW, compactRec.baseReceipt().chosenEffort());
        assertEquals(768, compactRec.recommendedMaxCompletionTokens());
        assertTrue(compactRec.dampingFactorGamma() < 1.0);
        assertTrue(compactRec.dampingRationale().contains("v16Unified:"));
        assertTrue(compactRec.dampingRationale().contains("earlyDampGamma="));

        // 校验非纯只读分析步在低新颖度长轨迹下亦能严格阻尼降档（MEDIUM -> LOW / 768）
        StepManifoldDifficultySignal analyticalDampStep = new StepManifoldDifficultySignal(
                CognitiveStepPhase.VERIFY_SYNTHESIZE, List.of(e1, e2), 0.30, 0.25, 3, 0,
                false, 0.05, DeepSeekReasoningEffort.MEDIUM, false
        );
        EpistemicDampedComputeReceipt downshiftedRec = policy.decideStepEffortV16Unified(
                "req-v16-downshift", 4, true, qVec,
                new EpistemicDampingSignal(analyticalDampStep, 0.01, 3, 4600L, 6000L, false),
                List.of(e1, e2), defaults
        );
        assertTrue(downshiftedRec.downshiftedByDamping());
        assertEquals(DeepSeekReasoningEffort.LOW, downshiftedRec.baseReceipt().chosenEffort());
        assertEquals(768, downshiftedRec.recommendedMaxCompletionTokens());

        // 反例：若存在多次拒答与高拓扑风险（hard escalation），即使 v16 紧缩配置激活，也不得压低关键安全帽
        StepManifoldDifficultySignal severeStep = new StepManifoldDifficultySignal(
                CognitiveStepPhase.COUNTERFACTUAL_REPAIR,
                List.of(e1, e2),
                0.85,
                0.70,
                4,
                2,
                true,
                0.80,
                DeepSeekReasoningEffort.HIGH,
                false
        );
        EpistemicDampedComputeReceipt severeRec = policy.decideStepEffortV16Unified(
                "req-v16-severe", 3, true, qVec,
                new EpistemicDampingSignal(severeStep, 0.60, 0, 2000L, 6000L, true),
                List.of(e1, e2), defaults
        );
        assertEquals(DeepSeekReasoningEffort.HIGH, severeRec.baseReceipt().chosenEffort());
        assertEquals(2048, severeRec.recommendedMaxCompletionTokens());
    }

    @Test
    void dualSystemV16UnifiedAbsorbsS2WithoutRegressionAndSyncsWithPrefixCoordinator() {
        StepComputePolicy policy = new StepComputePolicy();
        policy.calibrateFromDefaultMultiHopPrior();
        MonotonicDualSystemGate gate = new MonotonicDualSystemGate();
        PrefixInvariantBudgetCoordinator coordinator = new PrefixInvariantBudgetCoordinator();
        SafeMonotonicCompositionArbiter smca = new SafeMonotonicCompositionArbiter();
        ModuleActivationMask mask = new ManifoldConditionedWorkspaceCompiler()
                .compile("req-v16-ds", "Multi-hop treaty verification", null, true, false, 8, 2)
                .activationMask();

        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Treaty of Ghent 1814", 1024);
        StepManifoldDifficultySignal s2Step = new StepManifoldDifficultySignal(
                CognitiveStepPhase.VERIFY_SYNTHESIZE, List.of(qVec), 0.15, 0.10, 3, 0,
                false, 0.20, DeepSeekReasoningEffort.MEDIUM, false
        );
        EpistemicDampingSignal dampingSig = new EpistemicDampingSignal(s2Step, 0.04, 2, 1500L, 5000L, true);
        MonotonicDualSystemSignal dsSignal = new MonotonicDualSystemSignal(
                dampingSig, 0.45, true, 1, MonotonicDualSystemSignal.DEFAULT_MAX_S1_FAST_STEPS, false, 0.05
        );

        MonotonicDualSystemReceipt dsReceipt = gate.decideStepV16Unified(
                "req-v16-ds", 2, qVec, dsSignal, List.of(qVec), policy, CompactRetrievalComputeConfig.defaults()
        );
        assertEquals(DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK, dsReceipt.modeAfter());
        // 已激活思考链时绝不逆切 NONE
        assertNotEquals(DeepSeekReasoningEffort.NONE, dsReceipt.chosenEffort());

        var syncDecision = coordinator.arbitrateEffortWithAtomicCapSync(
                "req-v16-ds", 2, gate, dsReceipt, mask, smca, true
        );
        assertTrue(syncDecision.preserveToolsSchemaOnFinalize());
        assertTrue(syncDecision.boundMaxCompletionTokensCap() >= PrefixInvariantBudgetCoordinator.LOW_MIN_COMPLETION_CAP);

        // 验证 StepEvidenceDriftTracker.observeStepWithMonotonicDualSystemV16 记录了轨迹建议
        StepEvidenceDriftTracker tracker = new StepEvidenceDriftTracker(
                new HypersphericalSupernetRouter(), new UnitSphereEmbeddingResolver());
        tracker.observeStepWithMonotonicDualSystemV16(
                "req-v16-track", "Treaty question", "read_passage_chunk",
                "Treaty of Ghent signed in Ghent.", dsSignal, gate, policy,
                CompactRetrievalComputeConfig.defaults(), HnscdsAblationConfig.g62HnscdsV16Unified(42L)
        );
        assertTrue(tracker.getLatestRecommendedEffort("req-v16-track").isPresent());
        assertTrue(tracker.getLatestRecommendedMaxTokens("req-v16-track").isPresent());
    }

    @Test
    void v16CompactBudgetEnforcesStep0Floor768Step1Floor1024AndDeepHopProtection() {
        StepComputePolicy policy = new StepComputePolicy();
        policy.calibrateFromDefaultMultiHopPrior();
        CompactRetrievalComputeConfig defaults = CompactRetrievalComputeConfig.defaults();

        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Who founded the third subsidiary?", 1024);
        float[] e1 = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Subsidiary history bulletin", 1024);
        float[] e2 = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Independent corporate filing", 1024);

        // 1. Step 0 保持紧凑 768 帽
        StepManifoldDifficultySignal step0Sig = new StepManifoldDifficultySignal(
                CognitiveStepPhase.EXPLORE_RETRIEVE, List.of(e1), 0.15, 0.10, 1, 0,
                false, 0.25, DeepSeekReasoningEffort.LOW, false
        );
        EpistemicDampedComputeReceipt step0Rec = policy.decideStepEffortV16Unified(
                "req-s0", 0, true, qVec,
                new EpistemicDampingSignal(step0Sig, 0.50, 0, 0L, 6000L, true),
                List.of(e1), defaults
        );
        assertEquals(DeepSeekReasoningEffort.LOW, step0Rec.baseReceipt().chosenEffort());
        assertEquals(768, step0Rec.recommendedMaxCompletionTokens());

        // 2. Step >= 1 且非连续低新颖度空转 (streak < 2) 时保障 1024 安全综合帽防思考链截断
        StepManifoldDifficultySignal step1Sig = new StepManifoldDifficultySignal(
                CognitiveStepPhase.EXPLORE_RETRIEVE, List.of(e1), 0.15, 0.10, 2, 0,
                false, 0.25, DeepSeekReasoningEffort.LOW, false
        );
        EpistemicDampedComputeReceipt step1Rec = policy.decideStepEffortV16Unified(
                "req-s1", 1, true, qVec,
                new EpistemicDampingSignal(step1Sig, 0.40, 0, 800L, 6000L, true),
                List.of(e1), defaults
        );
        assertEquals(DeepSeekReasoningEffort.LOW, step1Rec.baseReceipt().chosenEffort());
        assertEquals(1024, step1Rec.recommendedMaxCompletionTokens());

        // 3. 当深跳 (>=3) 且新息持续涌入 (deltaI >= 0.08, streak == 0, psi < 0.45) 时触发深跳保护保留 MEDIUM
        StepManifoldDifficultySignal deepHopSig = new StepManifoldDifficultySignal(
                CognitiveStepPhase.VERIFY_SYNTHESIZE, List.of(e1, e2), 0.70, 0.65, 3, 0,
                false, 0.02, DeepSeekReasoningEffort.MEDIUM, false
        );
        EpistemicDampedComputeReceipt deepHopRec = policy.decideStepEffortV16Unified(
                "req-deep", 2, true, qVec,
                new EpistemicDampingSignal(deepHopSig, 0.20, 0, 1200L, 6000L, true),
                List.of(e1, e2), defaults
        );
        assertNotEquals(DeepSeekReasoningEffort.LOW, deepHopRec.baseReceipt().chosenEffort(),
                "深跳持续涌入高新息时应绕开纯检索锁定，保留 MEDIUM/HIGH 桥接推演能力");
        assertTrue(deepHopRec.recommendedMaxCompletionTokens() >= 1280);
    }
}

package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.benchmark.evaluation.RealBailianMultiTurnExperimentDriver;
import tech.qiantong.qknow.hermes.cognitive.composition.CompiledWorkspacePlan;
import tech.qiantong.qknow.hermes.cognitive.composition.ManifoldConditionedWorkspaceCompiler;
import tech.qiantong.qknow.hermes.cognitive.control.CacheInvariantPrefixSpec;
import tech.qiantong.qknow.hermes.cognitive.control.PrefixInvariantBudgetCoordinator;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 17.4 (H-NSCDS v12) 51 维消融向后兼容、单根千 Token 字节不变性与驱动接线契约单测。
 */
class Phase17_4HnscdsV12SynergyAndWiringContractTest {

    @Test
    void ablationConfigExpandsTo51DimensionsPreservingLegacyConstructorsAndG43ToG46() {
        var c8 = new HnscdsAblationConfig("C8", true, true, true, true, true, true, 42L);
        var c47 = new HnscdsAblationConfig("C47", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true);

        for (HnscdsAblationConfig legacy : List.of(c8, c47)) {
            assertFalse(legacy.exogenousPremiseBimodalContractEnabled());
            assertFalse(legacy.predicateScopedTemporalRefusalEnabled());
            assertFalse(legacy.clauseAnchoredSlotPrecisionGuardEnabled());
            assertFalse(legacy.v12SynergyOrchestrationEnabled());
        }

        var g43 = HnscdsAblationConfig.fromProfileId("G43_V12_EPB_TA", 42L);
        assertTrue(g43.v11SynergyOrchestrationEnabled());
        assertTrue(g43.exogenousPremiseBimodalContractEnabled());
        assertFalse(g43.predicateScopedTemporalRefusalEnabled());

        var g44 = HnscdsAblationConfig.fromProfileId("G44_V12_PST_CR", 42L);
        assertTrue(g44.exogenousPremiseBimodalContractEnabled());
        assertTrue(g44.predicateScopedTemporalRefusalEnabled());
        assertFalse(g44.clauseAnchoredSlotPrecisionGuardEnabled());

        var g45 = HnscdsAblationConfig.fromProfileId("G45_V12_CAS_PC", 42L);
        assertTrue(g45.predicateScopedTemporalRefusalEnabled());
        assertTrue(g45.clauseAnchoredSlotPrecisionGuardEnabled());
        assertFalse(g45.v12SynergyOrchestrationEnabled());

        var g46 = HnscdsAblationConfig.fromProfileId("G46_HNSCDS_V12_ULTIMATE", 42L);
        assertTrue(g46.v11SynergyOrchestrationEnabled());
        assertTrue(g46.exogenousPremiseBimodalContractEnabled());
        assertTrue(g46.predicateScopedTemporalRefusalEnabled());
        assertTrue(g46.clauseAnchoredSlotPrecisionGuardEnabled());
        assertTrue(g46.v12SynergyOrchestrationEnabled());

        var matrix = HnscdsAblationConfig.v12ExtendedMatrix(42L);
        assertEquals(10, matrix.size());
        assertEquals("G46_HNSCDS_V12_ULTIMATE", matrix.get(matrix.size() - 1).profileId());
    }

    @Test
    void singleRootSystemPromptRemainsByteIdenticalBetweenV11AndV12Above1024Tokens() {
        var mcwc = new ManifoldConditionedWorkspaceCompiler();
        var coordinator = new PrefixInvariantBudgetCoordinator();
        List<String> canonicalTools = List.of(
                "search_hippocampal_graph", "read_passage_chunk", "batch_read_passages",
                "compute_table_metric", "commit_high_risk_action", "execute_verified_codeact"
        );

        CompiledWorkspacePlan plan1 = mcwc.compile("r-tb", "Compute the total average ratio from table", null, true, false, 1, 1);
        CompiledWorkspacePlan plan2 = mcwc.compile("r-mh", "Who is the founder of the second entity?", null, false, false, 10, 3);

        CacheInvariantPrefixSpec spec1 = coordinator.compileSuperThresholdUnifiedPrefix(plan1, canonicalTools);
        CacheInvariantPrefixSpec spec2 = coordinator.compileSuperThresholdUnifiedPrefix(plan2, canonicalTools);

        assertEquals(spec1.rootPromptSha256(), spec2.rootPromptSha256());
        assertEquals(spec1.unifiedRootSystemPrompt(), spec2.unifiedRootSystemPrompt());
        assertTrue(spec1.meetsProviderCacheThreshold());
        assertTrue(spec1.conservativeBpeTokensWithTools() >= 1024);
    }

    @Test
    void driverIntegratesAllThreeV12ModulesAndTelemetryCleanly() throws Exception {
        Path driverPath = resolveDriverPath();
        String src = Files.readString(driverPath, StandardCharsets.UTF_8);

        assertTrue(src.contains("ExogenousPremiseAndBimodalContractEngine"));
        assertTrue(src.contains("PredicateScopedTemporalBinder"));
        assertTrue(src.contains("ClauseAnchoredSlotAndPrecisionGuard"));
        assertTrue(src.contains("v12_epb_archetype"));
        assertTrue(src.contains("v12_pst_unrelated_quarantined"));
        assertTrue(src.contains("v12_premise_contrastive_refusal_applied"));
        assertTrue(src.contains("v12_cas_nested_slot_repaired"));
        assertTrue(src.contains("v12_cas_date_precision_closed"));
        assertTrue(src.contains("buildIsolatedRecoveryUserPromptWithQuota"));
        assertTrue(src.contains("CAS-PC Clean Natural Recovery Active"));
        assertNotNull(RealBailianMultiTurnExperimentDriver.class);
    }

    private static Path resolveDriverPath() {
        for (Path p : List.of(
                Path.of("qknow-hermes/qknow-hermes-core/src/main/java/tech/qiantong/qknow/hermes/benchmark/evaluation/RealBailianMultiTurnExperimentDriver.java"),
                Path.of("backend/qknow-hermes/qknow-hermes-core/src/main/java/tech/qiantong/qknow/hermes/benchmark/evaluation/RealBailianMultiTurnExperimentDriver.java"),
                Path.of("../qknow-hermes/qknow-hermes-core/src/main/java/tech/qiantong/qknow/hermes/benchmark/evaluation/RealBailianMultiTurnExperimentDriver.java")
        )) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("未定位到 RealBailianMultiTurnExperimentDriver.java");
    }
}

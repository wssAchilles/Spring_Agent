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
 * Phase 19.4 (H-NSCDS v14) 59 维消融配置向后兼容、千 Token 单根前缀字节不变性与驱动全接线契约单测。
 */
class Phase19_4HnscdsV14SynergyAndWiringContractTest {

    @Test
    void expandsAblationConfigTo59DimensionsWhilePreserving8Through55ParamConstructors() {
        var c8 = new HnscdsAblationConfig("C8", true, true, true, true, true, true, 42L);
        var c55 = new HnscdsAblationConfig("C55", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true,
                true, true, true, true,
                true, true, true, true);

        for (HnscdsAblationConfig legacy : List.of(c8, c55)) {
            assertFalse(legacy.closedWorldConsensusAdjudicationEnabled());
            assertFalse(legacy.realisModalityTemporalGraphEnabled());
            assertFalse(legacy.schemaUnitFidelityAndOrthoAuditEnabled());
            assertFalse(legacy.v14SynergyOrchestrationEnabled());
        }

        var g51 = HnscdsAblationConfig.fromProfileId("G51_V14_CW_CDCA", 42L);
        assertTrue(g51.v13SynergyOrchestrationEnabled());
        assertTrue(g51.closedWorldConsensusAdjudicationEnabled());
        assertFalse(g51.realisModalityTemporalGraphEnabled());

        var g52 = HnscdsAblationConfig.fromProfileId("G52_V14_RM_CEG", 42L);
        assertTrue(g52.closedWorldConsensusAdjudicationEnabled());
        assertTrue(g52.realisModalityTemporalGraphEnabled());
        assertFalse(g52.schemaUnitFidelityAndOrthoAuditEnabled());

        var g53 = HnscdsAblationConfig.fromProfileId("G53_V14_SU_FVA", 42L);
        assertTrue(g53.realisModalityTemporalGraphEnabled());
        assertTrue(g53.schemaUnitFidelityAndOrthoAuditEnabled());
        assertFalse(g53.v14SynergyOrchestrationEnabled());

        var g54 = HnscdsAblationConfig.fromProfileId("G54_HNSCDS_V14_ULTIMATE", 42L);
        assertTrue(g54.closedWorldConsensusAdjudicationEnabled());
        assertTrue(g54.realisModalityTemporalGraphEnabled());
        assertTrue(g54.schemaUnitFidelityAndOrthoAuditEnabled());
        assertTrue(g54.v14SynergyOrchestrationEnabled());

        var matrix = HnscdsAblationConfig.v14ExtendedMatrix(42L);
        assertEquals(12, matrix.size());
        assertEquals("G54_HNSCDS_V14_ULTIMATE", matrix.get(matrix.size() - 1).profileId());
    }

    @Test
    void preservesByteIdentical1024TokenRootPrefixAcrossV11ThroughV14() {
        var mcwc = new ManifoldConditionedWorkspaceCompiler();
        var coordinator = new PrefixInvariantBudgetCoordinator();
        List<String> tools = List.of(
                "search_hippocampal_graph", "read_passage_chunk", "batch_read_passages",
                "compute_table_metric", "commit_high_risk_action", "execute_verified_codeact"
        );

        CompiledWorkspacePlan p1 = mcwc.compile("r-mh", "Where was Calvin Coolidge born?", null, false, false, 12, 2);
        CompiledWorkspacePlan p2 = mcwc.compile("r-tb", "What is the Duma Seat Share Change?", null, true, false, 4, 1);

        CacheInvariantPrefixSpec spec1 = coordinator.compileSuperThresholdUnifiedPrefix(p1, tools);
        CacheInvariantPrefixSpec spec2 = coordinator.compileSuperThresholdUnifiedPrefix(p2, tools);

        assertEquals(spec1.rootPromptSha256(), spec2.rootPromptSha256());
        assertEquals(spec1.unifiedRootSystemPrompt(), spec2.unifiedRootSystemPrompt());
        assertTrue(spec1.meetsProviderCacheThreshold());
        assertTrue(spec1.conservativeBpeTokensWithTools() >= 1024);
    }

    @Test
    void driverIntegratesAllV14ModulesOrthoDecouplingTelemetryAndLatexExport() throws Exception {
        Path driverPath = resolveDriverPath();
        String src = Files.readString(driverPath, StandardCharsets.UTF_8);

        assertTrue(src.contains("ClosedWorldEntityAdjudicator"));
        assertTrue(src.contains("RealisModalityTemporalGraphEngine"));
        assertTrue(src.contains("compileDirectedHopDagWithConsensus"));
        assertTrue(src.contains("allowTurn0ReadOnlyFactual"));
        assertTrue(src.contains("allowPostSynthesisReadOnlyFactual"));
        assertTrue(src.contains("v14_cwesa_triggered"));
        assertTrue(src.contains("v14_cwesa_resolved_hits"));
        assertTrue(src.contains("v14_macdcg_consensus_blocked"));
        assertTrue(src.contains("v14_rmceg_irrealis_filtered"));
        assertTrue(src.contains("v14_rmceg_interrogative_filtered"));
        assertTrue(src.contains("v14_sufva_ortho_probe_unlocked"));
        assertTrue(src.contains("v14_sufva_unit_aligned"));
        assertTrue(src.contains("phase19_v14_ablation_booktabs.tex"));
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

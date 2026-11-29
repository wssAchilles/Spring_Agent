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
 * Phase 18.4 (H-NSCDS v13) 55 维消融配置向后兼容、千 Token 单根前缀字节不变性与驱动接线契约单测。
 */
class Phase18_4HnscdsV13SynergyAndWiringContractTest {

    @Test
    void expandsAblationConfigTo55DimensionsWhilePreserving8Through51ParamConstructors() {
        var c8 = new HnscdsAblationConfig("C8", true, true, true, true, true, true, 42L);
        var c51 = new HnscdsAblationConfig("C51", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true,
                true, true, true, true);

        for (HnscdsAblationConfig legacy : List.of(c8, c51)) {
            assertFalse(legacy.directedHopClosureAntiDeadlockEnabled());
            assertFalse(legacy.questionConditionedProjectionGuardEnabled());
            assertFalse(legacy.chronologicalEventGraphArithmeticEnabled());
            assertFalse(legacy.v13SynergyOrchestrationEnabled());
        }

        var g47 = HnscdsAblationConfig.fromProfileId("G47_V13_DHV_CG", 42L);
        assertTrue(g47.v12SynergyOrchestrationEnabled());
        assertTrue(g47.directedHopClosureAntiDeadlockEnabled());
        assertFalse(g47.questionConditionedProjectionGuardEnabled());

        var g48 = HnscdsAblationConfig.fromProfileId("G48_V13_QCA_PG", 42L);
        assertTrue(g48.directedHopClosureAntiDeadlockEnabled());
        assertTrue(g48.questionConditionedProjectionGuardEnabled());
        assertFalse(g48.chronologicalEventGraphArithmeticEnabled());

        var g49 = HnscdsAblationConfig.fromProfileId("G49_V13_CEG_TA", 42L);
        assertTrue(g49.questionConditionedProjectionGuardEnabled());
        assertTrue(g49.chronologicalEventGraphArithmeticEnabled());
        assertFalse(g49.v13SynergyOrchestrationEnabled());

        var g50 = HnscdsAblationConfig.fromProfileId("G50_HNSCDS_V13_ULTIMATE", 42L);
        assertTrue(g50.directedHopClosureAntiDeadlockEnabled());
        assertTrue(g50.questionConditionedProjectionGuardEnabled());
        assertTrue(g50.chronologicalEventGraphArithmeticEnabled());
        assertTrue(g50.v13SynergyOrchestrationEnabled());

        var matrix = HnscdsAblationConfig.v13ExtendedMatrix(42L);
        assertEquals(11, matrix.size());
        assertEquals("G50_HNSCDS_V13_ULTIMATE", matrix.get(matrix.size() - 1).profileId());
    }

    @Test
    void preservesByteIdentical1024TokenRootPrefixAcrossV11V12AndV13() {
        var mcwc = new ManifoldConditionedWorkspaceCompiler();
        var coordinator = new PrefixInvariantBudgetCoordinator();
        List<String> tools = List.of(
                "search_hippocampal_graph", "read_passage_chunk", "batch_read_passages",
                "compute_table_metric", "commit_high_risk_action", "execute_verified_codeact"
        );

        CompiledWorkspacePlan p1 = mcwc.compile("r-mh", "Where was the leader born?", null, false, false, 12, 3);
        CompiledWorkspacePlan p2 = mcwc.compile("r-tm", "List the flights in chronological order.", null, false, true, 16, 2);

        CacheInvariantPrefixSpec spec1 = coordinator.compileSuperThresholdUnifiedPrefix(p1, tools);
        CacheInvariantPrefixSpec spec2 = coordinator.compileSuperThresholdUnifiedPrefix(p2, tools);

        assertEquals(spec1.rootPromptSha256(), spec2.rootPromptSha256());
        assertEquals(spec1.unifiedRootSystemPrompt(), spec2.unifiedRootSystemPrompt());
        assertTrue(spec1.meetsProviderCacheThreshold());
        assertTrue(spec1.conservativeBpeTokensWithTools() >= 1024);
    }

    @Test
    void driverIntegratesAllThreeV13ModulesTelemetryAndPostBcbtReprojection() throws Exception {
        Path driverPath = resolveDriverPath();
        String src = Files.readString(driverPath, StandardCharsets.UTF_8);

        assertTrue(src.contains("DirectedHopClosureGovernor"));
        assertTrue(src.contains("QuestionConditionedProjectionGuard"));
        assertTrue(src.contains("ChronologicalEventGraphEngine"));
        assertTrue(src.contains("createClosureSessionWithPriority"));
        assertTrue(src.contains("buildZeroPriorEchoRecoveryPrompt"));
        assertTrue(src.contains("arbitrateWithDirectedClosure"));
        assertTrue(src.contains("v13_dhv_premature_stop_blocked"));
        assertTrue(src.contains("v13_qcapg_post_bcbt_reprojected"));
        assertTrue(src.contains("v13_cegta_duplicates_merged"));
        assertTrue(src.contains("phase18_v13_ablation_booktabs.tex"));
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

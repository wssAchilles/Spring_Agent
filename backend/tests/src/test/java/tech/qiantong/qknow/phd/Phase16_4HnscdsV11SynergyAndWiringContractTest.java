package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.benchmark.evaluation.RealBailianMultiTurnExperimentDriver;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 16.4 (H-NSCDS v11) 47 维消融向后兼容与实验驱动接线契约单测。
 */
class Phase16_4HnscdsV11SynergyAndWiringContractTest {

    @Test
    void ablationConfigExpandsTo47DimensionsPreserving43ParamConstructorAndG39ToG42() {
        var c8 = new HnscdsAblationConfig("C8", true, true, true, true, true, true, 42L);
        var c43 = new HnscdsAblationConfig("C43", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true);

        for (HnscdsAblationConfig legacy : List.of(c8, c43)) {
            assertFalse(legacy.prefixInvariantBudgetSyncEnabled());
            assertFalse(legacy.traceGroundedLosslessProjectionEnabled());
            assertFalse(legacy.quasiIdClosureOrthogonalGuardEnabled());
            assertFalse(legacy.v11SynergyOrchestrationEnabled());
        }

        var g39 = HnscdsAblationConfig.fromProfileId("G39_V11_PIM_BSC", 42L);
        assertTrue(g39.v10SynergyOrchestrationEnabled());
        assertTrue(g39.prefixInvariantBudgetSyncEnabled());
        assertFalse(g39.traceGroundedLosslessProjectionEnabled());

        var g40 = HnscdsAblationConfig.fromProfileId("G40_V11_TGL_AP", 42L);
        assertTrue(g40.prefixInvariantBudgetSyncEnabled());
        assertTrue(g40.traceGroundedLosslessProjectionEnabled());
        assertFalse(g40.quasiIdClosureOrthogonalGuardEnabled());

        var g41 = HnscdsAblationConfig.fromProfileId("G41_V11_QIC_OGV", 42L);
        assertTrue(g41.traceGroundedLosslessProjectionEnabled());
        assertTrue(g41.quasiIdClosureOrthogonalGuardEnabled());
        assertFalse(g41.v11SynergyOrchestrationEnabled());

        var g42 = HnscdsAblationConfig.fromProfileId("G42_HNSCDS_V11_ULTIMATE", 42L);
        assertTrue(g42.v10SynergyOrchestrationEnabled());
        assertTrue(g42.prefixInvariantBudgetSyncEnabled());
        assertTrue(g42.traceGroundedLosslessProjectionEnabled());
        assertTrue(g42.quasiIdClosureOrthogonalGuardEnabled());
        assertTrue(g42.v11SynergyOrchestrationEnabled());

        var matrix = HnscdsAblationConfig.v11ExtendedMatrix(42L);
        assertEquals(9, matrix.size());
        assertEquals("G42_HNSCDS_V11_ULTIMATE", matrix.get(matrix.size() - 1).profileId());
    }

    @Test
    void driverIntegratesAllThreeV11ModulesAndFinalizesWithOptionsPreserved() throws Exception {
        Path driverPath = resolveDriverPath();
        String src = Files.readString(driverPath, StandardCharsets.UTF_8);

        assertTrue(src.contains("PrefixInvariantBudgetCoordinator"));
        assertTrue(src.contains("BidirectionalLosslessProjector"));
        assertTrue(src.contains("QuasiIdentifierClosureIsolator"));
        assertTrue(src.contains("OrthogonalGuardrailVerificationArbiter"));
        assertTrue(src.contains("FullEvidenceVault"));
        assertTrue(src.contains("finSync.preserveToolsSchemaOnFinalize()"));
        assertTrue(src.contains("v11_finalize_tools_preserved"));
        assertTrue(src.contains("v11_qic_leak_free"));
        assertTrue(src.contains("qicReceipt.priorHijackNeutralized()"), "QIC 恢复必须执行单调无害中断门禁");
        assertTrue(src.contains("PIM-BSC Deep-Read Verification Floor"), "必须包含多文档零精读早停门禁");
        assertTrue(src.contains("v11QicNaturalFallbackUsed"), "必须包含 QIC 未中和时的自然语言降级恢复接线");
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

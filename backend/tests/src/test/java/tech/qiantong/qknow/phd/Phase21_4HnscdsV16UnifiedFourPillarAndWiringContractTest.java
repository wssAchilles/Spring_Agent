package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.agent.AgentOrchestrator;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.benchmark.evaluation.RealBailianMultiTurnExperimentDriver;
import tech.qiantong.qknow.hermes.cognitive.adjudication.OneShotClosedWorldRecoveryCoordinator;
import tech.qiantong.qknow.hermes.cognitive.composition.UnifiedFourPillarControlPlane;
import tech.qiantong.qknow.hermes.cognitive.speculative.LatticeGatedSpeculativePrefetcher;
import tech.qiantong.qknow.hermes.cognitive.treesearch.HardDefectGatedRefinementPolicy;
import tech.qiantong.qknow.hermes.config.HermesPhdEnginesAutoConfiguration;
import tech.qiantong.qknow.hermes.controller.PhdStudioObservabilityController;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 21.4 (SM-AP)：H-NSCDS Unified / v16 67 维消融矩阵、四大正交支柱控制面与双端接线契约单测。
 */
class Phase21_4HnscdsV16UnifiedFourPillarAndWiringContractTest {

    @Test
    void expandsAblationConfigTo67DimensionsAndBuildsV16UnifiedMatrix() {
        var c8 = new HnscdsAblationConfig("C8", true, true, true, true, true, true, 42L);
        var c63 = new HnscdsAblationConfig("C63", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true,
                true, true, true, true,
                true, true, true, true,
                true, true, true, true,
                true, true, true, true);
        var g58 = HnscdsAblationConfig.g58HnscdsV15Ultimate(42L);

        for (HnscdsAblationConfig legacy : List.of(c8, c63, g58)) {
            assertFalse(legacy.canonicalSpeculativeBatchPrefetchEnabled());
            assertFalse(legacy.hardDefectRefinementAndOneShotRecoveryEnabled());
            assertFalse(legacy.retrievalDampedCompactBudgetEnabled());
            assertFalse(legacy.v16UnifiedFourPillarEnabled());
        }

        var g59 = HnscdsAblationConfig.fromProfileId("G59_V16_LG_STP_V2", 42L);
        assertTrue(g59.v15SynergyOrchestrationEnabled());
        assertTrue(g59.canonicalSpeculativeBatchPrefetchEnabled());
        assertFalse(g59.hardDefectRefinementAndOneShotRecoveryEnabled());

        var g60 = HnscdsAblationConfig.fromProfileId("G60_V16_HDG_CW", 42L);
        assertTrue(g60.canonicalSpeculativeBatchPrefetchEnabled());
        assertTrue(g60.hardDefectRefinementAndOneShotRecoveryEnabled());
        assertFalse(g60.retrievalDampedCompactBudgetEnabled());

        var g61 = HnscdsAblationConfig.fromProfileId("G61_V16_RD_CB", 42L);
        assertTrue(g61.hardDefectRefinementAndOneShotRecoveryEnabled());
        assertTrue(g61.retrievalDampedCompactBudgetEnabled());
        assertFalse(g61.v16UnifiedFourPillarEnabled());

        var g62 = HnscdsAblationConfig.fromProfileId("G62_HNSCDS_V16_UNIFIED", 42L);
        assertTrue(g62.canonicalSpeculativeBatchPrefetchEnabled());
        assertTrue(g62.hardDefectRefinementAndOneShotRecoveryEnabled());
        assertTrue(g62.retrievalDampedCompactBudgetEnabled());
        assertTrue(g62.v16UnifiedFourPillarEnabled());

        var matrix = HnscdsAblationConfig.v16UnifiedMatrix(42L);
        assertEquals(8, matrix.size());
        assertEquals("G62_HNSCDS_V16_UNIFIED", matrix.get(matrix.size() - 1).profileId());
    }

    @Test
    void unifiedFourPillarControlPlaneAndStudioControllerExposeV16Telemetry() {
        HardDefectGatedRefinementPolicy hdgPolicy = new HardDefectGatedRefinementPolicy();
        OneShotClosedWorldRecoveryCoordinator oneShotCw = new OneShotClosedWorldRecoveryCoordinator();
        LatticeGatedSpeculativePrefetcher prefetcher = new LatticeGatedSpeculativePrefetcher();
        UnifiedFourPillarControlPlane controlPlane = new UnifiedFourPillarControlPlane();

        try {
            Map<String, Object> unifiedMap = controlPlane.buildUnifiedTelemetryMap(
                    HnscdsAblationConfig.g62HnscdsV16Unified(42L)
            );
            assertEquals("H-NSCDS Unified / v16 (Phase 21)", unifiedMap.get("architectureVersion"));
            assertEquals("G62_HNSCDS_V16_UNIFIED", unifiedMap.get("activeProfile"));
            assertEquals(Boolean.TRUE, unifiedMap.get("v16UnifiedActive"));
            assertTrue(unifiedMap.containsKey("pillar1PicSe"));
            assertTrue(unifiedMap.containsKey("pillar2BthOm"));
            assertTrue(unifiedMap.containsKey("pillar3LvNse"));
            assertTrue(unifiedMap.containsKey("pillar4SmAp"));

            // 验证 PhdStudioObservabilityController 无库直接实例化 + setter 装配
            PhdStudioObservabilityController controller = new PhdStudioObservabilityController(
                    null, null, null, null, null
            );
            controller.setUnifiedFourPillarControlPlane(controlPlane);
            controller.setHardDefectGatedRefinementPolicy(hdgPolicy);
            controller.setOneShotClosedWorldRecoveryCoordinator(oneShotCw);
            controller.setLatticeGatedSpeculativePrefetcher(prefetcher);

            var res = controller.getTelemetry();
            assertNotNull(res);
            Map<String, Object> payload = res.getData();
            assertNotNull(payload);
            assertTrue(payload.containsKey("v16UnifiedFourPillars"));
            assertTrue(payload.containsKey("v16SynergyGovernance"));

            @SuppressWarnings("unchecked")
            Map<String, Object> gov = (Map<String, Object>) payload.get("v16SynergyGovernance");
            assertEquals(67, gov.get("ablationDimensions"));
            assertEquals("G0..G62", gov.get("profilesSupported"));
            assertNotNull(HermesPhdEnginesAutoConfiguration.class);
        } finally {
            prefetcher.clearRequest("req-p21-4");
        }
    }

    @Test
    void orchestratorAutoConfigAndExperimentDriverWirePhase21V16EndToEnd() throws Exception {
        String driverSrc = Files.readString(resolveRepoPath(
                "qknow-hermes/qknow-hermes-core/src/main/java/tech/qiantong/qknow/hermes/benchmark/evaluation/RealBailianMultiTurnExperimentDriver.java"
        ), StandardCharsets.UTF_8);
        assertTrue(driverSrc.contains("HardDefectGatedRefinementPolicy"));
        assertTrue(driverSrc.contains("OneShotClosedWorldRecoveryCoordinator"));
        assertTrue(driverSrc.contains("scheduleCanonicalPrefetchForTitles"));
        assertTrue(driverSrc.contains("consumeBatchReadWithSpeculativeFallback"));
        assertTrue(driverSrc.contains("decideStepV16Unified"));
        assertTrue(driverSrc.contains("ONE_SHOT_CLOSED_WORLD"));
        assertTrue(driverSrc.contains("phase21_v16_ablation_booktabs.tex"));

        String orchSrc = Files.readString(resolveRepoPath(
                "qknow-hermes/qknow-hermes-core/src/main/java/tech/qiantong/qknow/hermes/agent/AgentOrchestrator.java"
        ), StandardCharsets.UTF_8);
        assertTrue(orchSrc.contains("consumeCanonicalReadIfReady"));
        assertTrue(orchSrc.contains("unifiedFourPillarControlPlane"));
        assertTrue(orchSrc.contains("hardDefectGatedRefinementPolicy"));

        String autoCfgSrc = Files.readString(resolveRepoPath(
                "qknow-hermes/qknow-hermes-core/src/main/java/tech/qiantong/qknow/hermes/config/HermesPhdEnginesAutoConfiguration.java"
        ), StandardCharsets.UTF_8);
        assertTrue(autoCfgSrc.contains("unifiedFourPillarControlPlane"));
        assertTrue(autoCfgSrc.contains("hardDefectGatedRefinementPolicy"));
        assertTrue(autoCfgSrc.contains("oneShotClosedWorldRecoveryCoordinator"));

        String serverCfgSrc = Files.readString(resolveRepoPath(
                "qknow-server/src/main/java/tech/qiantong/qknow/server/config/HermesConfiguration.java"
        ), StandardCharsets.UTF_8);
        assertTrue(serverCfgSrc.contains("unifiedFourPillarControlPlane"));
        assertNotNull(AgentOrchestrator.class);
        assertNotNull(RealBailianMultiTurnExperimentDriver.class);
    }

    private static Path resolveRepoPath(String relPath) {
        for (Path p : List.of(
                Path.of(relPath),
                Path.of("backend/" + relPath),
                Path.of("../" + relPath)
        )) {
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("未定位到目标源码文件: " + relPath);
    }
}

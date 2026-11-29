package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.cognitive.context.HypersphericalInfoBottleneckDistiller;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemGate;
import tech.qiantong.qknow.hermes.cognitive.control.StepComputePolicy;
import tech.qiantong.qknow.hermes.cognitive.supernet.HypersphericalSupernetRouter;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotClosureEngine;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraphCompiler;
import tech.qiantong.qknow.hermes.config.HermesPhdEnginesAutoConfiguration;
import tech.qiantong.qknow.hermes.controller.PhdStudioObservabilityController;
import tech.qiantong.qknow.hermes.flow.stategraph.journal.PgStepJournalStateCheckpointer;
import tech.qiantong.qknow.hermes.memory.bitemporal.BiTemporalHippocampalGraphEngine;
import tech.qiantong.qknow.hermes.prefix.PrefixCacheStabilityAuditor;
import tech.qiantong.qknow.hermes.tool.hoare.HoareToolContractGateway;
import tech.qiantong.qknow.hermes.transaction.frontier.FrontierGatedToolTransactionManager;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 12.4 (H-NSCDS v7) 31 维消融配置向后兼容、双端 Spring Bean 装配与遥测契约单测。
 */
class Phase12_4HnscdsV7SynergyAndWiringContractTest {

    @Test
    void ablationConfigPreservesAllLegacyConstructorsAndSupportsG23ToG26() {
        var c8 = new HnscdsAblationConfig("C8", true, true, true, true, true, true, 42L);
        var c11 = new HnscdsAblationConfig("C11", true, true, true, true, true, true, 42L,
                true, true, true);
        var c14 = new HnscdsAblationConfig("C14", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true);
        var c19 = new HnscdsAblationConfig("C19", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true);
        var c23 = new HnscdsAblationConfig("C23", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true);
        var c27 = new HnscdsAblationConfig("C27", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true);

        for (HnscdsAblationConfig legacy : List.of(c8, c11, c14, c19, c23, c27)) {
            assertFalse(legacy.monotonicDualSystemGateEnabled());
            assertFalse(legacy.hypersphericalObsDistillerEnabled());
            assertFalse(legacy.evidenceSlotClosureFalsificationEnabled());
            assertFalse(legacy.v7SynergyOrchestrationEnabled());
        }

        var g23 = HnscdsAblationConfig.fromProfileId("G23", 42L);
        assertTrue(g23.monotonicDualSystemGateEnabled());
        assertFalse(g23.hypersphericalObsDistillerEnabled());

        var g24 = HnscdsAblationConfig.fromProfileId("G24_V7_HIB_OD", 42L);
        assertTrue(g24.monotonicDualSystemGateEnabled());
        assertTrue(g24.hypersphericalObsDistillerEnabled());
        assertFalse(g24.evidenceSlotClosureFalsificationEnabled());

        var g25 = HnscdsAblationConfig.fromProfileId("G25", 42L);
        assertTrue(g25.evidenceSlotClosureFalsificationEnabled());
        assertFalse(g25.v7SynergyOrchestrationEnabled());

        var g26 = HnscdsAblationConfig.fromProfileId("G26_HNSCDS_V7_ULTIMATE", 42L);
        assertTrue(g26.v6PrefixConservingSynergyEnabled());
        assertTrue(g26.monotonicDualSystemGateEnabled());
        assertTrue(g26.hypersphericalObsDistillerEnabled());
        assertTrue(g26.evidenceSlotClosureFalsificationEnabled());
        assertTrue(g26.v7SynergyOrchestrationEnabled());

        var matrix = HnscdsAblationConfig.v7ExtendedMatrix(42L);
        assertEquals(10, matrix.size());
        assertEquals("G26_HNSCDS_V7_ULTIMATE", matrix.get(matrix.size() - 1).profileId());
    }

    @Test
    void bothServerAndHermesConfigsRegisterAllFourPhase12Beans() throws Exception {
        Set<String> hermesBeans = extractBeanMethodNames(HermesPhdEnginesAutoConfiguration.class);
        Path serverConfigPath = resolveServerConfigPath();
        String serverConfigSource = Files.readString(serverConfigPath, StandardCharsets.UTF_8);

        for (String requiredBean : List.of(
                "monotonicDualSystemGate",
                "hypersphericalInfoBottleneckDistiller",
                "evidenceSlotGraphCompiler",
                "evidenceSlotClosureEngine")) {
            assertTrue(hermesBeans.contains(requiredBean),
                    "HermesPhdEnginesAutoConfiguration 缺少 Bean: " + requiredBean);
            assertTrue(serverConfigSource.contains(requiredBean + "("),
                    "HermesConfiguration 缺少对等 @Bean: " + requiredBean);
        }
        assertTrue(serverConfigSource.contains("setMonotonicDualSystemGate"));
        assertTrue(serverConfigSource.contains("setHypersphericalInfoBottleneckDistiller"));
        assertTrue(serverConfigSource.contains("setEvidenceSlotGraphCompiler"));
        assertTrue(serverConfigSource.contains("setEvidenceSlotClosureEngine"));
    }

    @Test
    void controllerExposesAllFourPhase12TelemetrySectionsPreservingLegacyV6Sections() {
        StepComputePolicy stepPolicy = new StepComputePolicy();
        stepPolicy.calibrateFromDefaultMultiHopPrior();

        PhdStudioObservabilityController controller = new PhdStudioObservabilityController(
                new PgStepJournalStateCheckpointer(),
                new FrontierGatedToolTransactionManager(null),
                new BiTemporalHippocampalGraphEngine("v7-ctrl-hippo"),
                new HoareToolContractGateway("v7-ctrl-hoare"),
                new HypersphericalSupernetRouter("v7-ctrl-router", 42L),
                new PrefixCacheStabilityAuditor(null),
                null
        );
        controller.setStepComputePolicy(stepPolicy);
        controller.setMonotonicDualSystemGate(new MonotonicDualSystemGate());
        controller.setHypersphericalInfoBottleneckDistiller(new HypersphericalInfoBottleneckDistiller());
        controller.setEvidenceSlotGraphCompiler(new EvidenceSlotGraphCompiler());
        controller.setEvidenceSlotClosureEngine(new EvidenceSlotClosureEngine());

        var res = controller.getTelemetry();
        assertEquals(200, res.getCode());
        Map<String, Object> data = res.getData();
        assertNotNull(data);

        // 严格保留 v6SynergyGovernance(27, G0..G22)
        assertTrue(data.containsKey("v6SynergyGovernance"));
        @SuppressWarnings("unchecked")
        Map<String, Object> v6Gov = (Map<String, Object>) data.get("v6SynergyGovernance");
        assertEquals(27, v6Gov.get("ablationDimensions"));
        assertEquals("G0..G22", v6Gov.get("profilesSupported"));

        // 新增全部 4 个 Phase 12 遥测节
        assertTrue(data.containsKey("mDsgDualSystemGate"));
        assertTrue(data.containsKey("hibOdObservationDistiller"));
        assertTrue(data.containsKey("escfSlotClosureFalsification"));
        assertTrue(data.containsKey("v7SynergyGovernance"));

        @SuppressWarnings("unchecked")
        Map<String, Object> v7Gov = (Map<String, Object>) data.get("v7SynergyGovernance");
        assertEquals(31, v7Gov.get("ablationDimensions"));
        assertEquals("G0..G26", v7Gov.get("profilesSupported"));
    }

    private static Path resolveServerConfigPath() {
        for (Path candidate : List.of(
                Path.of("qknow-server/src/main/java/tech/qiantong/qknow/server/config/HermesConfiguration.java"),
                Path.of("backend/qknow-server/src/main/java/tech/qiantong/qknow/server/config/HermesConfiguration.java"),
                Path.of("../qknow-server/src/main/java/tech/qiantong/qknow/server/config/HermesConfiguration.java")
        )) {
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("未定位到 HermesConfiguration.java");
    }

    private static Set<String> extractBeanMethodNames(Class<?> configClass) {
        Set<String> names = new HashSet<>();
        for (Method m : configClass.getDeclaredMethods()) {
            if (m.isAnnotationPresent(Bean.class)) {
                names.add(m.getName());
            }
        }
        return names;
    }
}

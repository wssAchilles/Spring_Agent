package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.cognitive.context.HypersphericalInfoBottleneckDistiller;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemGate;
import tech.qiantong.qknow.hermes.cognitive.control.StepComputePolicy;
import tech.qiantong.qknow.hermes.cognitive.projection.FormalAnswerProjectionEngine;
import tech.qiantong.qknow.hermes.cognitive.supernet.HypersphericalSupernetRouter;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotClosureEngine;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraphCompiler;
import tech.qiantong.qknow.hermes.config.HermesPhdEnginesAutoConfiguration;
import tech.qiantong.qknow.hermes.controller.PhdStudioObservabilityController;
import tech.qiantong.qknow.hermes.flow.stategraph.journal.PgStepJournalStateCheckpointer;
import tech.qiantong.qknow.hermes.memory.bitemporal.BiTemporalHippocampalGraphEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.CounterfactualEntityDisambiguator;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.DeAliasedTemporalAnchorResolver;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.NeuroSymbolicStateDiffEngine;
import tech.qiantong.qknow.hermes.memory.multihop.HypersphericalMultiHopPprWavefrontEngine;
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
 * Phase 13.4 (H-NSCDS v8) 35 维消融配置向后兼容、双端 Spring Bean 装配与联邦遥测契约单测。
 */
class Phase13_4HnscdsV8SynergyAndWiringContractTest {

    @Test
    void ablationConfigPreservesAllSevenLegacyConstructorsAndSupportsG27ToG30() {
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
        var c31 = new HnscdsAblationConfig("C31", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true);

        for (HnscdsAblationConfig legacy : List.of(c8, c11, c14, c19, c23, c27, c31)) {
            assertFalse(legacy.hypersphericalMultiHopWavefrontEnabled());
            assertFalse(legacy.formalAnswerProjectionEnabled());
            assertFalse(legacy.neuroSymbolicDiffTemporalViewEnabled());
            assertFalse(legacy.v8SynergyOrchestrationEnabled());
        }

        var g27 = HnscdsAblationConfig.fromProfileId("G27_V8_H_PMSE", 42L);
        assertTrue(g27.hypersphericalMultiHopWavefrontEnabled());
        assertFalse(g27.formalAnswerProjectionEnabled());

        var g28 = HnscdsAblationConfig.fromProfileId("G28", 42L);
        assertTrue(g28.hypersphericalMultiHopWavefrontEnabled());
        assertTrue(g28.formalAnswerProjectionEnabled());
        assertFalse(g28.neuroSymbolicDiffTemporalViewEnabled());

        var g29 = HnscdsAblationConfig.fromProfileId("G29_V8_NS_DDV", 42L);
        assertTrue(g29.neuroSymbolicDiffTemporalViewEnabled());
        assertFalse(g29.v8SynergyOrchestrationEnabled());

        var g30 = HnscdsAblationConfig.fromProfileId("G30_HNSCDS_V8_ULTIMATE", 42L);
        assertTrue(g30.v7SynergyOrchestrationEnabled());
        assertTrue(g30.hypersphericalMultiHopWavefrontEnabled());
        assertTrue(g30.formalAnswerProjectionEnabled());
        assertTrue(g30.neuroSymbolicDiffTemporalViewEnabled());
        assertTrue(g30.v8SynergyOrchestrationEnabled());

        var matrix = HnscdsAblationConfig.v8ExtendedMatrix(42L);
        assertEquals(11, matrix.size());
        assertEquals("G30_HNSCDS_V8_ULTIMATE", matrix.get(matrix.size() - 1).profileId());
    }

    @Test
    void bothServerAndHermesConfigsRegisterAllFivePhase13Beans() throws Exception {
        Set<String> hermesBeans = extractBeanMethodNames(HermesPhdEnginesAutoConfiguration.class);
        Path serverConfigPath = resolveServerConfigPath();
        String serverConfigSource = Files.readString(serverConfigPath, StandardCharsets.UTF_8);

        for (String requiredBean : List.of(
                "hypersphericalMultiHopPprWavefrontEngine",
                "formalAnswerProjectionEngine",
                "neuroSymbolicStateDiffEngine",
                "deAliasedTemporalAnchorResolver",
                "counterfactualEntityDisambiguator")) {
            assertTrue(hermesBeans.contains(requiredBean),
                    "HermesPhdEnginesAutoConfiguration 缺少 Bean: " + requiredBean);
            assertTrue(serverConfigSource.contains(requiredBean + "("),
                    "HermesConfiguration 缺少对等 @Bean: " + requiredBean);
        }
        assertTrue(serverConfigSource.contains("setHypersphericalMultiHopPprWavefrontEngine"));
        assertTrue(serverConfigSource.contains("setFormalAnswerProjectionEngine"));
        assertTrue(serverConfigSource.contains("setNeuroSymbolicStateDiffEngine"));
        assertTrue(serverConfigSource.contains("setDeAliasedTemporalAnchorResolver"));
        assertTrue(serverConfigSource.contains("setCounterfactualEntityDisambiguator"));
    }

    @Test
    void controllerExposesPhase13TelemetryPreservingLegacyV6AndV7Governance() {
        StepComputePolicy stepPolicy = new StepComputePolicy();
        stepPolicy.calibrateFromDefaultMultiHopPrior();

        PhdStudioObservabilityController controller = new PhdStudioObservabilityController(
                new PgStepJournalStateCheckpointer(),
                new FrontierGatedToolTransactionManager(null),
                new BiTemporalHippocampalGraphEngine("v8-ctrl-hippo"),
                new HoareToolContractGateway("v8-ctrl-hoare"),
                new HypersphericalSupernetRouter("v8-ctrl-router", 42L),
                new PrefixCacheStabilityAuditor(null),
                null
        );
        controller.setStepComputePolicy(stepPolicy);
        controller.setMonotonicDualSystemGate(new MonotonicDualSystemGate());
        controller.setHypersphericalInfoBottleneckDistiller(new HypersphericalInfoBottleneckDistiller());
        controller.setEvidenceSlotGraphCompiler(new EvidenceSlotGraphCompiler());
        controller.setEvidenceSlotClosureEngine(new EvidenceSlotClosureEngine());
        controller.setHypersphericalMultiHopPprWavefrontEngine(new HypersphericalMultiHopPprWavefrontEngine());
        controller.setFormalAnswerProjectionEngine(new FormalAnswerProjectionEngine());
        controller.setNeuroSymbolicStateDiffEngine(new NeuroSymbolicStateDiffEngine());
        controller.setDeAliasedTemporalAnchorResolver(new DeAliasedTemporalAnchorResolver());
        controller.setCounterfactualEntityDisambiguator(new CounterfactualEntityDisambiguator());

        var res = controller.getTelemetry();
        assertEquals(200, res.getCode());
        Map<String, Object> data = res.getData();
        assertNotNull(data);

        // 严格保留既有 v6 & v7 遥测键
        @SuppressWarnings("unchecked")
        Map<String, Object> v6Gov = (Map<String, Object>) data.get("v6SynergyGovernance");
        assertEquals(27, v6Gov.get("ablationDimensions"));
        assertEquals("G0..G22", v6Gov.get("profilesSupported"));

        @SuppressWarnings("unchecked")
        Map<String, Object> v7Gov = (Map<String, Object>) data.get("v7SynergyGovernance");
        assertEquals(31, v7Gov.get("ablationDimensions"));
        assertEquals("G0..G26", v7Gov.get("profilesSupported"));

        // 新增 Phase 13 v8 四大遥测节
        assertTrue(data.containsKey("hPmseMultiHopWavefront"));
        assertTrue(data.containsKey("fasapAnswerProjection"));
        assertTrue(data.containsKey("nsDdvDifferentialTemporal"));
        assertTrue(data.containsKey("v8SynergyGovernance"));

        @SuppressWarnings("unchecked")
        Map<String, Object> v8Gov = (Map<String, Object>) data.get("v8SynergyGovernance");
        assertEquals(35, v8Gov.get("ablationDimensions"));
        assertEquals("G0..G30", v8Gov.get("profilesSupported"));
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

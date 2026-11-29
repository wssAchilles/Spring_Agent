package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.cognitive.adjudication.CounterfactualDualHypothesisAdjudicator;
import tech.qiantong.qknow.hermes.cognitive.composition.ManifoldConditionedWorkspaceCompiler;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.control.StepComputePolicy;
import tech.qiantong.qknow.hermes.cognitive.supernet.HypersphericalSupernetRouter;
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
 * Phase 14.4 (H-NSCDS v9) 39 维消融向后兼容、双端 Bean 装配与联邦遥测契约单测。
 */
class Phase14_4HnscdsV9SynergyAndWiringContractTest {

    @Test
    void ablationConfigExpandsTo39DimensionsPreservingAllLegacyConstructorsAndG31ToG34() {
        var c8 = new HnscdsAblationConfig("C8", true, true, true, true, true, true, 42L);
        var c35 = new HnscdsAblationConfig("C35", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true);
        for (HnscdsAblationConfig legacy : List.of(c8, c35)) {
            assertFalse(legacy.manifoldWorkspaceCompilerEnabled());
            assertFalse(legacy.safeMonotonicCompositionEnabled());
            assertFalse(legacy.counterfactualDualHypothesisEnabled());
            assertFalse(legacy.v9SynergyOrchestrationEnabled());
        }

        var g31 = HnscdsAblationConfig.fromProfileId("G31_V9_MCWC", 42L);
        assertTrue(g31.manifoldWorkspaceCompilerEnabled());
        assertFalse(g31.safeMonotonicCompositionEnabled());

        var g32 = HnscdsAblationConfig.fromProfileId("G32_V9_SMCA", 42L);
        assertTrue(g32.manifoldWorkspaceCompilerEnabled());
        assertTrue(g32.safeMonotonicCompositionEnabled());
        assertFalse(g32.counterfactualDualHypothesisEnabled());

        var g33 = HnscdsAblationConfig.fromProfileId("G33_V9_CDHA", 42L);
        assertTrue(g33.counterfactualDualHypothesisEnabled());
        assertFalse(g33.v9SynergyOrchestrationEnabled());

        var g34 = HnscdsAblationConfig.fromProfileId("G34_HNSCDS_V9_ULTIMATE", 42L);
        assertTrue(g34.v8SynergyOrchestrationEnabled());
        assertTrue(g34.manifoldWorkspaceCompilerEnabled());
        assertTrue(g34.safeMonotonicCompositionEnabled());
        assertTrue(g34.counterfactualDualHypothesisEnabled());
        assertTrue(g34.v9SynergyOrchestrationEnabled());

        var matrix = HnscdsAblationConfig.v9ExtendedMatrix(42L);
        assertEquals(12, matrix.size());
        assertEquals("G34_HNSCDS_V9_ULTIMATE", matrix.get(matrix.size() - 1).profileId());
    }

    @Test
    void bothServerAndHermesConfigsRegisterAllThreePhase14Beans() throws Exception {
        Set<String> hermesBeans = extractBeanMethodNames(HermesPhdEnginesAutoConfiguration.class);
        Path serverConfigPath = resolveServerConfigPath();
        String serverConfigSource = Files.readString(serverConfigPath, StandardCharsets.UTF_8);

        for (String requiredBean : List.of(
                "manifoldConditionedWorkspaceCompiler",
                "safeMonotonicCompositionArbiter",
                "counterfactualDualHypothesisAdjudicator")) {
            assertTrue(hermesBeans.contains(requiredBean),
                    "HermesPhdEnginesAutoConfiguration 缺少 Bean: " + requiredBean);
            assertTrue(serverConfigSource.contains(requiredBean + "("),
                    "HermesConfiguration 缺少对等 @Bean: " + requiredBean);
        }
        assertTrue(serverConfigSource.contains("setManifoldConditionedWorkspaceCompiler"));
        assertTrue(serverConfigSource.contains("setSafeMonotonicCompositionArbiter"));
        assertTrue(serverConfigSource.contains("setCounterfactualDualHypothesisAdjudicator"));
    }

    @Test
    void controllerExposesPhase14TelemetryPreservingV6ToV8Governance() {
        StepComputePolicy stepPolicy = new StepComputePolicy();
        stepPolicy.calibrateFromDefaultMultiHopPrior();

        PhdStudioObservabilityController controller = new PhdStudioObservabilityController(
                new PgStepJournalStateCheckpointer(),
                new FrontierGatedToolTransactionManager(null),
                new BiTemporalHippocampalGraphEngine("v9-ctrl-hippo"),
                new HoareToolContractGateway("v9-ctrl-hoare"),
                new HypersphericalSupernetRouter("v9-ctrl-router", 42L),
                new PrefixCacheStabilityAuditor(null),
                null
        );
        controller.setStepComputePolicy(stepPolicy);
        controller.setManifoldConditionedWorkspaceCompiler(new ManifoldConditionedWorkspaceCompiler());
        controller.setSafeMonotonicCompositionArbiter(new SafeMonotonicCompositionArbiter());
        controller.setCounterfactualDualHypothesisAdjudicator(new CounterfactualDualHypothesisAdjudicator());

        var res = controller.getTelemetry();
        assertEquals(200, res.getCode());
        Map<String, Object> data = res.getData();
        assertNotNull(data);

        assertTrue(data.containsKey("mcwcWorkspaceCompiler"));
        assertTrue(data.containsKey("smcaCompositionArbiter"));
        assertTrue(data.containsKey("cdhaDualHypothesis"));
        assertTrue(data.containsKey("v9SynergyGovernance"));
        assertTrue(data.containsKey("v8SynergyGovernance"));

        @SuppressWarnings("unchecked")
        Map<String, Object> v9Gov = (Map<String, Object>) data.get("v9SynergyGovernance");
        assertEquals(39, v9Gov.get("ablationDimensions"));
        assertEquals("G0..G34", v9Gov.get("profilesSupported"));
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

package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.cognitive.adjudication.ReversibleSymbolicEntitySubstitutor;
import tech.qiantong.qknow.hermes.cognitive.composition.BlockAlignedUnifiedPrefixFuser;
import tech.qiantong.qknow.hermes.cognitive.control.StepComputePolicy;
import tech.qiantong.qknow.hermes.cognitive.supernet.HypersphericalSupernetRouter;
import tech.qiantong.qknow.hermes.config.HermesPhdEnginesAutoConfiguration;
import tech.qiantong.qknow.hermes.controller.PhdStudioObservabilityController;
import tech.qiantong.qknow.hermes.flow.stategraph.journal.PgStepJournalStateCheckpointer;
import tech.qiantong.qknow.hermes.memory.bitemporal.BiTemporalHippocampalGraphEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.SpeakerProvenanceCalendarEngine;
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
 * Phase 15.4 (H-NSCDS v10) 43 维消融向后兼容、双端 Bean 装配与联邦遥测契约单测。
 */
class Phase15_4HnscdsV10SynergyAndWiringContractTest {

    @Test
    void ablationConfigExpandsTo43DimensionsPreserving39ParamConstructorAndG35ToG38() {
        var c8 = new HnscdsAblationConfig("C8", true, true, true, true, true, true, 42L);
        var c39 = new HnscdsAblationConfig("C39", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true);
        for (HnscdsAblationConfig legacy : List.of(c8, c39)) {
            assertFalse(legacy.blockAlignedUnifiedPrefixEnabled());
            assertFalse(legacy.reversibleSymbolicCounterfactualEnabled());
            assertFalse(legacy.speakerProvenanceCalendarEnabled());
            assertFalse(legacy.v10SynergyOrchestrationEnabled());
        }

        var g35 = HnscdsAblationConfig.fromProfileId("G35_V10_BUPF", 42L);
        assertTrue(g35.v9SynergyOrchestrationEnabled());
        assertTrue(g35.blockAlignedUnifiedPrefixEnabled());
        assertFalse(g35.reversibleSymbolicCounterfactualEnabled());

        var g36 = HnscdsAblationConfig.fromProfileId("G36_V10_RSES_CDHA", 42L);
        assertTrue(g36.blockAlignedUnifiedPrefixEnabled());
        assertTrue(g36.reversibleSymbolicCounterfactualEnabled());
        assertFalse(g36.speakerProvenanceCalendarEnabled());

        var g37 = HnscdsAblationConfig.fromProfileId("G37_V10_SP_DCA", 42L);
        assertTrue(g37.speakerProvenanceCalendarEnabled());
        assertFalse(g37.v10SynergyOrchestrationEnabled());

        var g38 = HnscdsAblationConfig.fromProfileId("G38_HNSCDS_V10_ULTIMATE", 42L);
        assertTrue(g38.v9SynergyOrchestrationEnabled());
        assertTrue(g38.blockAlignedUnifiedPrefixEnabled());
        assertTrue(g38.reversibleSymbolicCounterfactualEnabled());
        assertTrue(g38.speakerProvenanceCalendarEnabled());
        assertTrue(g38.v10SynergyOrchestrationEnabled());

        var matrix = HnscdsAblationConfig.v10ExtendedMatrix(42L);
        assertEquals(13, matrix.size());
        assertEquals("G38_HNSCDS_V10_ULTIMATE", matrix.get(matrix.size() - 1).profileId());
    }

    @Test
    void bothServerAndHermesConfigsRegisterAllThreePhase15Beans() throws Exception {
        Set<String> hermesBeans = extractBeanMethodNames(HermesPhdEnginesAutoConfiguration.class);
        Path serverConfigPath = resolveServerConfigPath();
        String serverConfigSource = Files.readString(serverConfigPath, StandardCharsets.UTF_8);

        for (String requiredBean : List.of(
                "blockAlignedUnifiedPrefixFuser",
                "reversibleSymbolicEntitySubstitutor",
                "speakerProvenanceCalendarEngine")) {
            assertTrue(hermesBeans.contains(requiredBean),
                    "HermesPhdEnginesAutoConfiguration 缺少 Bean: " + requiredBean);
            assertTrue(serverConfigSource.contains(requiredBean + "("),
                    "HermesConfiguration 缺少对等 @Bean: " + requiredBean);
        }
        assertTrue(serverConfigSource.contains("setBlockAlignedUnifiedPrefixFuser"));
        assertTrue(serverConfigSource.contains("setReversibleSymbolicEntitySubstitutor"));
        assertTrue(serverConfigSource.contains("setSpeakerProvenanceCalendarEngine"));
    }

    @Test
    void controllerExposesPhase15TelemetryPreservingV6ToV9GovernanceAndFederationKeys() throws Exception {
        StepComputePolicy stepPolicy = new StepComputePolicy();
        stepPolicy.calibrateFromDefaultMultiHopPrior();

        PhdStudioObservabilityController controller = new PhdStudioObservabilityController(
                new PgStepJournalStateCheckpointer(),
                new FrontierGatedToolTransactionManager(null),
                new BiTemporalHippocampalGraphEngine("v10-ctrl-hippo"),
                new HoareToolContractGateway("v10-ctrl-hoare"),
                new HypersphericalSupernetRouter("v10-ctrl-router", 42L),
                new PrefixCacheStabilityAuditor(null),
                null
        );
        controller.setStepComputePolicy(stepPolicy);
        controller.setBlockAlignedUnifiedPrefixFuser(new BlockAlignedUnifiedPrefixFuser());
        controller.setReversibleSymbolicEntitySubstitutor(new ReversibleSymbolicEntitySubstitutor());
        controller.setSpeakerProvenanceCalendarEngine(new SpeakerProvenanceCalendarEngine());

        var res = controller.getTelemetry();
        assertEquals(200, res.getCode());
        Map<String, Object> data = res.getData();
        assertNotNull(data);

        assertTrue(data.containsKey("bupfUnifiedPrefix"));
        assertTrue(data.containsKey("rsesCdhaSymbolicAdjudicator"));
        assertTrue(data.containsKey("spDcaProvenanceCalendar"));
        assertTrue(data.containsKey("v10SynergyGovernance"));
        assertTrue(data.containsKey("v9SynergyGovernance"));

        @SuppressWarnings("unchecked")
        Map<String, Object> v10Gov = (Map<String, Object>) data.get("v10SynergyGovernance");
        assertEquals(43, v10Gov.get("ablationDimensions"));
        assertEquals("G0..G38", v10Gov.get("profilesSupported"));

        Path ctrlPath = resolveControllerSourcePath();
        String ctrlSource = Files.readString(ctrlPath, StandardCharsets.UTF_8);
        assertTrue(ctrlSource.contains("\"bupfUnifiedPrefix\", \"rsesCdhaSymbolicAdjudicator\", \"spDcaProvenanceCalendar\", \"v10SynergyGovernance\""));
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

    private static Path resolveControllerSourcePath() {
        for (Path candidate : List.of(
                Path.of("qknow-hermes/qknow-hermes-core/src/main/java/tech/qiantong/qknow/hermes/controller/PhdStudioObservabilityController.java"),
                Path.of("backend/qknow-hermes/qknow-hermes-core/src/main/java/tech/qiantong/qknow/hermes/controller/PhdStudioObservabilityController.java"),
                Path.of("../qknow-hermes/qknow-hermes-core/src/main/java/tech/qiantong/qknow/hermes/controller/PhdStudioObservabilityController.java")
        )) {
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("未定位到 PhdStudioObservabilityController.java");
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

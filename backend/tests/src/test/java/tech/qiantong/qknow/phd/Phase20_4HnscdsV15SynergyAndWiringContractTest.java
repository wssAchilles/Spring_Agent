package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.benchmark.evaluation.RealBailianMultiTurnExperimentDriver;
import tech.qiantong.qknow.hermes.cognitive.composition.CompiledWorkspacePlan;
import tech.qiantong.qknow.hermes.cognitive.composition.ManifoldConditionedWorkspaceCompiler;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.control.CacheInvariantPrefixSpec;
import tech.qiantong.qknow.hermes.cognitive.control.PrefixInvariantBudgetCoordinator;
import tech.qiantong.qknow.hermes.memory.bitemporal.BiTemporalHippocampalGraphEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.DeAliasedTemporalAnchorResolver;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.ProvenanceAnnotatedSession;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.SpeakerProvenanceCalendarEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.TemporalOrdinalEventGraphEngine;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 20.4 (H-NSCDS v15, TO-CEG) 63 维消融向后兼容、千 Token 单根前缀字节不变性、
 * 仲裁器白名单与端到端长程记忆混合场景契约单测。
 */
class Phase20_4HnscdsV15SynergyAndWiringContractTest {

    @Test
    void expandsAblationConfigTo63DimensionsWhilePreserving8Through59ParamConstructors() {
        var c8 = new HnscdsAblationConfig("C8", true, true, true, true, true, true, 42L);
        var c59 = new HnscdsAblationConfig("C59", true, true, true, true, true, true, 42L,
                true, true, true, true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true, true, true, true, true,
                true, true, true, true,
                true, true, true, true,
                true, true, true, true,
                true, true, true, true);
        var g54 = HnscdsAblationConfig.g54HnscdsV14Ultimate(42L);

        for (HnscdsAblationConfig legacy : List.of(c8, c59, g54)) {
            assertFalse(legacy.biTemporalEventAnchoringEnabled());
            assertFalse(legacy.eventFrameCorefClusteringEnabled());
            assertFalse(legacy.temporalOrdinalPartialOrderEnabled());
            assertFalse(legacy.v15SynergyOrchestrationEnabled());
        }

        var g55 = HnscdsAblationConfig.fromProfileId("G55_V15_BTR_EA", 42L);
        assertTrue(g55.v14SynergyOrchestrationEnabled());
        assertTrue(g55.biTemporalEventAnchoringEnabled());
        assertFalse(g55.eventFrameCorefClusteringEnabled());

        var g56 = HnscdsAblationConfig.fromProfileId("G56_V15_EF_CEC", 42L);
        assertTrue(g56.biTemporalEventAnchoringEnabled());
        assertTrue(g56.eventFrameCorefClusteringEnabled());
        assertFalse(g56.temporalOrdinalPartialOrderEnabled());

        var g57 = HnscdsAblationConfig.fromProfileId("G57_V15_TO_PCM", 42L);
        assertTrue(g57.eventFrameCorefClusteringEnabled());
        assertTrue(g57.temporalOrdinalPartialOrderEnabled());
        assertFalse(g57.v15SynergyOrchestrationEnabled());

        var g58 = HnscdsAblationConfig.fromProfileId("G58", 42L);
        assertEquals("G58_HNSCDS_V15_ULTIMATE", g58.profileId());
        assertTrue(g58.biTemporalEventAnchoringEnabled());
        assertTrue(g58.eventFrameCorefClusteringEnabled());
        assertTrue(g58.temporalOrdinalPartialOrderEnabled());
        assertTrue(g58.v15SynergyOrchestrationEnabled());

        var matrix = HnscdsAblationConfig.v15ExtendedMatrix(42L);
        assertEquals(13, matrix.size());
        assertEquals("G58_HNSCDS_V15_ULTIMATE", matrix.get(matrix.size() - 1).profileId());
    }

    @Test
    void preservesRootPrefixInvarianceAndArbiterDualGroundedWhitelist() {
        var mcwc = new ManifoldConditionedWorkspaceCompiler();
        var coordinator = new PrefixInvariantBudgetCoordinator();
        List<String> tools = List.of(
                "search_hippocampal_graph", "read_passage_chunk", "batch_read_passages",
                "compute_table_metric", "commit_high_risk_action", "execute_verified_codeact"
        );
        CompiledWorkspacePlan p1 = mcwc.compile("r-lm", "What is the order of flights I took?", null, false, true, 10, 2);
        CompiledWorkspacePlan p2 = mcwc.compile("r-tb", "What was the share change?", null, true, false, 4, 1);

        CacheInvariantPrefixSpec spec1 = coordinator.compileSuperThresholdUnifiedPrefix(p1, tools);
        CacheInvariantPrefixSpec spec2 = coordinator.compileSuperThresholdUnifiedPrefix(p2, tools);

        assertEquals(spec1.rootPromptSha256(), spec2.rootPromptSha256());
        assertTrue(spec1.meetsProviderCacheThreshold());
        assertTrue(spec1.conservativeBpeTokensWithTools() >= 1024);

        // 验证 SafeMonotonicCompositionArbiter 新白名单强制 dualGrounded=true
        SafeMonotonicCompositionArbiter arbiter = new SafeMonotonicCompositionArbiter();
        var rejected = arbiter.arbitrateSurfaceProjection(
                "r-a1", "Which flight came first?", "JetBlue", "JetBlue, Delta",
                List.of("TOCEG_ORDINAL_CHAIN_ALIGNED"), false);
        assertFalse(rejected.accepted());
        assertTrue(rejected.revertedToV6Anchor());

        var accepted = arbiter.arbitrateSurfaceProjection(
                "r-a2", "Which flight came first?", "JetBlue", "JetBlue, Delta",
                List.of("TOCEG_ORDINAL_CHAIN_ALIGNED"), true);
        assertTrue(accepted.accepted());
    }

    @Test
    void orchestratesEndToEndMixedLongMemEvalScenarioAndFeedsWitnessAudit() throws Exception {
        SpeakerProvenanceCalendarEngine cal = new SpeakerProvenanceCalendarEngine(new DeAliasedTemporalAnchorResolver());
        TemporalOrdinalEventGraphEngine toCeg = new TemporalOrdinalEventGraphEngine();
        BiTemporalHippocampalGraphEngine hippo = new BiTemporalHippocampalGraphEngine();
        long refMs = System.currentTimeMillis();

        List<ProvenanceAnnotatedSession> sessions = List.of(
                cal.annotateFullSessionOnce("s0",
                        "User: I took a flight with JetBlue from SFO to BOS today.\nUser: I'm planning to check Spirit Airlines later.",
                        "2022/11/17 (Thu) 09:15", refMs - 86400_000L * 100, refMs),
                cal.annotateFullSessionOnce("s1",
                        "User: On my flight from New York to Los Angeles on February 10th, I watched two movies on American Airlines.\nUser: Should I apply for a Delta card?",
                        "2023/01/15 (Sun) 23:33", refMs - 86400_000L * 45, refMs),
                cal.annotateFullSessionOnce("s2",
                        "User: I had a great flight with Delta from Boston to Atlanta today.",
                        "2023/01/28 (Sat) 10:00", refMs - 86400_000L * 32, refMs),
                cal.annotateFullSessionOnce("s3",
                        "User: I took an American Airlines flight from New York to Los Angeles today.",
                        "2023/02/10 (Fri) 16:02", refMs - 86400_000L * 18, refMs)
        );

        var receipt = toCeg.buildTemporalOrdinalGraph(
                "req-v15-e2e",
                "What is the order of airlines I flew with from earliest to latest?",
                null,
                sessions,
                LocalDate.of(2023, 3, 2),
                hippo,
                true, true, true, 18
        );

        assertTrue(receipt.irrealisFilteredCount() >= 1);
        assertTrue(receipt.interrogativeFilteredCount() >= 1);
        assertTrue(receipt.ordinalChainReceipt().acyclicVerified());
        assertEquals(3, receipt.orderedEvents().size(), "跨会话重复提及的 American Airlines 航班应坍缩合并为一类");
        assertEquals("2022-11-17", receipt.orderedEvents().get(0).resolvedIsoDate());
        assertEquals("2023-01-28", receipt.orderedEvents().get(1).resolvedIsoDate());
        assertEquals("2023-02-10", receipt.orderedEvents().get(2).resolvedIsoDate(),
                "S1 无年份 Feb 10th 必须向 S3 强锚 today(2023-02-10) 坍缩而非停留在 2022-02-10");
        assertTrue(receipt.renderedUnifiedGraphBlock().contains("<temporal_ordinal_event_graph"));
        assertTrue(receipt.renderedUnifiedGraphBlock().contains("--PRECEDES(+"));

        // 验证向后置见证审计转换不再丢空节点列表
        var auditView = receipt.toChronologicalReceiptForWitnessAudit();
        assertEquals(receipt.orderedEvents().size(), auditView.topologicallyOrderedEvents().size());

        // 验证驱动接线、单块替换与遥测落盘代码存在
        Path driverPath = resolveDriverPath();
        String src = Files.readString(driverPath, StandardCharsets.UTF_8);
        assertTrue(src.contains("TemporalOrdinalEventGraphEngine"));
        assertTrue(src.contains("v15_toceg_strong_anchors_collapsed"));
        assertTrue(src.contains("v15_toceg_single_view_replaced"));
        assertTrue(src.contains("phase20_v15_ablation_booktabs.tex"));
        assertNotNull(RealBailianMultiTurnExperimentDriver.class);
    }

    @Test
    void guardsPastMonthIntentAgainstReferenceSuffixAndRetainsRelativeClauseGraduationDates() {
        SpeakerProvenanceCalendarEngine cal = new SpeakerProvenanceCalendarEngine(new DeAliasedTemporalAnchorResolver());
        TemporalOrdinalEventGraphEngine toCeg = new TemporalOrdinalEventGraphEngine();
        BiTemporalHippocampalGraphEngine hippo = new BiTemporalHippocampalGraphEngine();
        long refMs = System.currentTimeMillis();

        // 1. 验证 (Current Reference Date: ...) 不得污染意图为 STATE_UPDATE_LATEST，且 past month 窗口不得误杀 "last month"
        String pastMonthQ = "Which grocery store did I spend the most money at in the past month? (Current Reference Date: 2023/05/30 (Tue) 20:10)";
        List<ProvenanceAnnotatedSession> grocerySessions = List.of(
                cal.annotateFullSessionOnce("s0",
                        "User: My sister and I went to Trader Joe's the week before last and spent $80.",
                        "2023/05/21 (Sun) 02:35", refMs - 86400_000L * 9, refMs),
                cal.annotateFullSessionOnce("s2",
                        "User: I placed an online order with Thrive Market last month and spent around $150 on organic products.",
                        "2023/05/25 (Thu) 11:52", refMs - 86400_000L * 5, refMs)
        );
        var groceryReceipt = toCeg.buildTemporalOrdinalGraph(
                "req-past-month", pastMonthQ, null, grocerySessions, LocalDate.of(2023, 5, 30),
                hippo, true, true, true, 18
        );
        assertEquals(tech.qiantong.qknow.hermes.memory.bitemporal.differential.ChronologicalEventGraphEngine.TemporalQueryIntent.GENERAL_EPISODIC,
                groceryReceipt.intent(), "(Current Reference Date: ...) 绝不能触发 STATE_UPDATE_LATEST");
        assertEquals(0, groceryReceipt.supersededStateCount());
        assertTrue(groceryReceipt.renderedUnifiedGraphBlock().contains("Thrive Market"));
        assertTrue(groceryReceipt.renderedUnifiedGraphBlock().contains("within30d=true"));
        assertTrue(groceryReceipt.renderedUnifiedGraphBlock().contains("[PAST_MONTH_30D_CANDIDATE]"));

        // 2. 验证带定语的计划句 "planning a spring break trip" + "I'm flying Spirit Airlines" 严格被实然隔离
        var spiritDec = tech.qiantong.qknow.hermes.memory.bitemporal.differential.RealisModalityTemporalGraphEngine
                .classifyClauseRealisModality("I'm also planning a spring break trip to Fort Lauderdale in March and I'm flying Spirit Airlines.");
        assertEquals(tech.qiantong.qknow.hermes.memory.bitemporal.differential.RealisModalityTemporalGraphEngine.EventRealisModality.IRREALIS_INTENT_PLAN,
                spiritDec.modality());

        // 3. 验证 "looking for gift ideas ... who graduated ... about two weeks ago" 保留真实实然事件与 OccurredOn 防二次减法守卫
        List<ProvenanceAnnotatedSession> gradSessions = List.of(
                cal.annotateFullSessionOnce("g0",
                        "User: My niece Emma just graduated yesterady.",
                        "2022/05/28 (Sat) 12:11", refMs - 86400_000L * 80, refMs),
                cal.annotateFullSessionOnce("g1",
                        "User: By the way, I just got back from my friend Rachel's master's degree graduation ceremony yesterday.",
                        "2022/06/22 (Wed) 15:59", refMs - 86400_000L * 55, refMs),
                cal.annotateFullSessionOnce("g2",
                        "User: I'm looking for some gift ideas for my cousin Alex, who graduated with a degree in engineering from college about two weeks ago.",
                        "2022/07/15 (Fri) 13:09", refMs - 86400_000L * 35, refMs)
        );
        var gradReceipt = toCeg.buildTemporalOrdinalGraph(
                "req-grad-order",
                "Who graduated first, second and third among Emma, Rachel and Alex? (Current Reference Date: 2022/08/20 (Sat) 11:32)",
                null, gradSessions, LocalDate.of(2022, 8, 20),
                hippo, true, true, true, 18
        );
        assertEquals(3, gradReceipt.orderedEvents().size());
        assertEquals("2022-05-27", gradReceipt.orderedEvents().get(0).resolvedIsoDate());
        assertTrue(gradReceipt.orderedEvents().get(0).entityLabel().contains("Emma"));
        assertEquals("2022-06-21", gradReceipt.orderedEvents().get(1).resolvedIsoDate());
        assertTrue(gradReceipt.orderedEvents().get(1).entityLabel().contains("Rachel"));
        assertEquals("2022-07-01", gradReceipt.orderedEvents().get(2).resolvedIsoDate());
        assertTrue(gradReceipt.orderedEvents().get(2).entityLabel().contains("Alex"));
        assertTrue(gradReceipt.renderedUnifiedGraphBlock().contains("OccurredOn=2022-07-01"));
        assertTrue(gradReceipt.renderedUnifiedGraphBlock().contains("ResolvedFromSession=2022-07-15"));
        assertTrue(gradReceipt.renderedUnifiedGraphBlock().contains("DO_NOT_REAPPLY_OFFSET"));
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

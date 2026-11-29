package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.ChronologicalEventGraphEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.DeAliasedTemporalAnchorResolver;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.ProvenanceAnnotatedSession;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.RealisModalityTemporalGraphEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.SpeakerProvenanceCalendarEngine;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 19.2 (H-NSCDS v14, RM-CEG) 三态实然情态滤波、尾部最新状态保护、260 字符窗口与序数意图契约单测。
 */
class Phase19_2RealisModalityTemporalGraphContractTest {

    @Test
    void filtersIrrealisPlansAndInterrogativesWhileRetainingConcessiveRealisFacts() {
        SpeakerProvenanceCalendarEngine cal = new SpeakerProvenanceCalendarEngine(new DeAliasedTemporalAnchorResolver());
        RealisModalityTemporalGraphEngine rmEngine = new RealisModalityTemporalGraphEngine();
        long refMs = System.currentTimeMillis();

        // 验证单句三态分类器
        assertEquals(RealisModalityTemporalGraphEngine.EventRealisModality.IRREALIS_INTENT_PLAN,
                RealisModalityTemporalGraphEngine.classifyClauseRealisModality("I'm planning a trip to Miami with Delta soon.").modality());
        assertEquals(RealisModalityTemporalGraphEngine.EventRealisModality.IRREALIS_INTENT_PLAN,
                RealisModalityTemporalGraphEngine.classifyClauseRealisModality("I'm considering flying American Airlines for spring break.").modality());
        assertEquals(RealisModalityTemporalGraphEngine.EventRealisModality.IRREALIS_INTENT_PLAN,
                RealisModalityTemporalGraphEngine.classifyClauseRealisModality("I'm leaning towards the JetBlue option next week.").modality());
        assertEquals(RealisModalityTemporalGraphEngine.EventRealisModality.IRREALIS_INTENT_PLAN,
                RealisModalityTemporalGraphEngine.classifyClauseRealisModality("I think I'll book Spirit Airlines tomorrow.").modality());
        assertEquals(RealisModalityTemporalGraphEngine.EventRealisModality.INTERROGATIVE_NON_EVENT,
                RealisModalityTemporalGraphEngine.classifyClauseRealisModality("Should I book a return flight on Delta instead?").modality());

        var concessive = RealisModalityTemporalGraphEngine.classifyClauseRealisModality(
                "I was considering Delta at first, but I ended up flying on United Airlines last weekend.");
        assertEquals(RealisModalityTemporalGraphEngine.EventRealisModality.REALIS_FACTUAL, concessive.modality());
        assertTrue(concessive.effectiveRealisClause().contains("United Airlines"));

        List<ProvenanceAnnotatedSession> sessions = List.of(
                cal.annotateFullSessionOnce("s0",
                        "User: I just got back from a red-eye flight on JetBlue from SFO to BOS.\nUser: I'm planning a trip using Delta miles later.",
                        "2022/11/17 (Thu) 09:15", refMs - 86400_000L * 100, refMs),
                cal.annotateFullSessionOnce("s1",
                        "User: I took a round-trip flight on Delta from Boston to Atlanta today.\nUser: Should I apply for an American Airlines card?",
                        "2023/01/15 (Sun) 23:33", refMs - 86400_000L * 45, refMs),
                cal.annotateFullSessionOnce("s2",
                        "User: I had a 1-hour delay on my United Airlines flight from Boston to Chicago today.\nUser: I'm considering booking Spirit Airlines in March.",
                        "2023/01/28 (Sat) 01:58", refMs - 86400_000L * 30, refMs),
                cal.annotateFullSessionOnce("s3",
                        "User: I'm leaning towards booking JetBlue next month. By the way, I had a terrible American Airlines flight from New York to Los Angeles today.",
                        "2023/02/10 (Fri) 16:02", refMs - 86400_000L * 15, refMs)
        );

        var receipt = rmEngine.buildRealisChronologicalEventGraph(
                "req-rm-1",
                "What is the order of airlines I flew with from earliest to latest?",
                null, sessions, LocalDate.of(2023, 3, 2), 18
        );

        assertEquals(ChronologicalEventGraphEngine.TemporalQueryIntent.CHRONOLOGICAL_ORDERING, receipt.intent());
        assertTrue(receipt.irrealisFilteredCount() >= 2, "必须过滤非实然计划意向子句");
        assertTrue(receipt.interrogativeFilteredCount() >= 1, "必须过滤疑问句");
        String rendered = receipt.renderedEventGraphBlock();
        assertFalse(rendered.contains("Spirit Airlines"), "未实际乘坐的考虑计划绝不允许混入实然航司时间图");
        assertTrue(rendered.contains("JetBlue"));
        assertTrue(rendered.contains("Delta"));
        assertTrue(rendered.contains("United Airlines"));
        assertTrue(rendered.contains("American Airlines"));
    }

    @Test
    void preservesTailLatestRealisStateOver18EventsAndLongClauses() {
        SpeakerProvenanceCalendarEngine cal = new SpeakerProvenanceCalendarEngine(new DeAliasedTemporalAnchorResolver());
        RealisModalityTemporalGraphEngine rmEngine = new RealisModalityTemporalGraphEngine();
        long refMs = System.currentTimeMillis();

        List<ProvenanceAnnotatedSession> sessions = new ArrayList<>();
        // 制造 20 条早期历史噪音实然句 + 1 条位于句尾(>140字符之后)的真实最新状态更新
        for (int i = 1; i <= 20; i++) {
            String day = String.format("2023/01/%02d (Mon) 10:00", i);
            sessions.add(cal.annotateFullSessionOnce("h_" + i,
                    "User: Session log " + i + " mentions my organic grocery shopping routine from OldMart Store.",
                    day, refMs - 86400_000L * (60 - i), refMs));
        }
        String longTailTurn = "User: Earlier this winter I visited several neighborhood stores and compared prices across town for weeks, "
                + "before finally deciding to switch everything; today I switched and now receive my weekly organic grocery delivery exclusively from MeadowBox Farms.";
        sessions.add(cal.annotateFullSessionOnce("s_latest", longTailTurn,
                "2023/03/10 (Fri) 09:00", refMs - 86400_000L * 2, refMs));

        var receipt = rmEngine.buildRealisChronologicalEventGraph(
                "req-rm-tail",
                "Where do I currently get my organic grocery delivery from?",
                null, sessions, LocalDate.of(2023, 3, 15), 18
        );

        assertEquals(ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST, receipt.intent());
        assertTrue(receipt.latestRealisPreserved());
        assertEquals(18, receipt.topologicallyOrderedEvents().size());
        var lastNode = receipt.topologicallyOrderedEvents().get(17);
        assertEquals("2023-03-10", lastNode.resolvedIsoDate(), "尾部最新实然状态绝不可被前向截断丢弃");
        assertTrue(lastNode.verbatimClauseSpan().contains("MeadowBox Farms"), "超长句句尾新状态实体必须保真渲染");
        assertTrue(receipt.renderedEventGraphBlock().contains("[LATEST_AUTHORITATIVE_STATE]"));
    }

    @Test
    void detectsOrdinalOrderingQueriesCleanly() {
        assertEquals(ChronologicalEventGraphEngine.TemporalQueryIntent.CHRONOLOGICAL_ORDERING,
                RealisModalityTemporalGraphEngine.classifyTemporalIntent(
                        "Who graduated first, second and third among Emma, Rachel and Alex?"));
        assertEquals(ChronologicalEventGraphEngine.TemporalQueryIntent.CHRONOLOGICAL_ORDERING,
                RealisModalityTemporalGraphEngine.classifyTemporalIntent(
                        "List the books from first to last."));
    }
}

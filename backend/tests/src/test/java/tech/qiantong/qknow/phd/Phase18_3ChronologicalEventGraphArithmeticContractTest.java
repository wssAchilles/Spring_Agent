package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.projection.FullEvidenceVault;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.ChronologicalEventGraphEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.DeAliasedTemporalAnchorResolver;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.ProvenanceAnnotatedSession;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.SpeakerProvenanceCalendarEngine;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 18.3 (H-NSCDS v13, CEG-TA) 跨会话无时间词事实捕获、S^1023 去重、拓扑排序与状态覆写单测。
 */
class Phase18_3ChronologicalEventGraphArithmeticContractTest {

    @Test
    void capturesTimelessFactsDeduplicatesAcrossSessionsAndTopologicallyOrdersOverSixSessions() {
        SpeakerProvenanceCalendarEngine cal = new SpeakerProvenanceCalendarEngine(new DeAliasedTemporalAnchorResolver());
        ChronologicalEventGraphEngine ceg = new ChronologicalEventGraphEngine();
        long refMs = System.currentTimeMillis();

        // 故意倒序传入 6 个会话，涵盖无时间词普通陈述、重复提及同事件与助手干扰句
        List<ProvenanceAnnotatedSession> sessions = List.of(
                cal.annotateFullSessionOnce("s5",
                        "User: We flew on SkyNorth Airlines for my brother's trip.\nAssistant: Have you tried Zenith Air?",
                        "2023/05/20 (Sat) 10:00", refMs - 86400_000L * 5, refMs),
                cal.annotateFullSessionOnce("s2",
                        "User: My first spring flight was on BlueWing Express.\nAssistant: Noted.",
                        "2023/02/10 (Fri) 09:00", refMs - 86400_000L * 100, refMs),
                cal.annotateFullSessionOnce("s4",
                        "User: Then in April I booked a ticket on SunJet Airways.\n",
                        "2023/04/12 (Wed) 12:00", refMs - 86400_000L * 40, refMs),
                cal.annotateFullSessionOnce("s1",
                        "User: Back in January I took AeroStar Flights to Seattle.\n",
                        "2023/01/05 (Thu) 15:00", refMs - 86400_000L * 140, refMs),
                cal.annotateFullSessionOnce("s5_dup",
                        "User: Earlier I mentioned we flew on SkyNorth Airlines for my brother's trip.\n",
                        "2023/05/22 (Mon) 11:00", refMs - 86400_000L * 3, refMs),
                cal.annotateFullSessionOnce("s3",
                        "User: In March I switched to CloudHop Air for a quick trip.\n",
                        "2023/03/15 (Wed) 14:00", refMs - 86400_000L * 70, refMs)
        );

        var receipt = ceg.buildChronologicalEventGraph(
                "req-ceg-order",
                "List the airlines I took flight trips on in chronological order.",
                null,
                sessions,
                LocalDate.of(2023, 5, 25),
                12
        );

        assertEquals(ChronologicalEventGraphEngine.TemporalQueryIntent.CHRONOLOGICAL_ORDERING, receipt.intent());
        assertEquals(5, receipt.topologicallyOrderedEvents().size(), "6 个用户陈述含 1 条跨会话重复提及，合并后应精确剩 5 项且不被 4 槽截断");
        assertTrue(receipt.duplicatesMerged() >= 1);
        assertFalse(receipt.renderedEventGraphBlock().contains("Zenith Air"), "严禁收入 ASSISTANT 轮次的干扰航司");

        // 严格单调时间拓扑序校验
        for (int i = 1; i < receipt.topologicallyOrderedEvents().size(); i++) {
            String prevDate = receipt.topologicallyOrderedEvents().get(i - 1).resolvedIsoDate();
            String currDate = receipt.topologicallyOrderedEvents().get(i).resolvedIsoDate();
            assertTrue(prevDate.compareTo(currDate) <= 0);
        }
        assertEquals("2023-01-05", receipt.topologicallyOrderedEvents().get(0).resolvedIsoDate());
        assertEquals("2023-05-20", receipt.topologicallyOrderedEvents().get(4).resolvedIsoDate());
    }

    @Test
    void marksSupersededStateUpdatesAndFlagsBareCountMissingNamedWitnesses() {
        SpeakerProvenanceCalendarEngine cal = new SpeakerProvenanceCalendarEngine(new DeAliasedTemporalAnchorResolver());
        ChronologicalEventGraphEngine ceg = new ChronologicalEventGraphEngine();
        long refMs = System.currentTimeMillis();

        // 1. 状态更新问句 SUPERSEDES 标记
        List<ProvenanceAnnotatedSession> storeSessions = List.of(
                cal.annotateFullSessionOnce("s_old",
                        "User: I buy my organic groceries from FreshCorner Market every week.",
                        "2023/01/10 (Tue) 08:00", refMs - 86400_000L * 60, refMs),
                cal.annotateFullSessionOnce("s_new",
                        "User: I switched and now order my organic groceries online from MeadowBox.",
                        "2023/03/01 (Wed) 09:00", refMs - 86400_000L * 10, refMs)
        );
        var stateReceipt = ceg.buildChronologicalEventGraph(
                "req-ceg-state",
                "Where do I currently order my organic groceries from?",
                null,
                storeSessions,
                LocalDate.of(2023, 3, 15),
                12
        );
        assertEquals(ChronologicalEventGraphEngine.TemporalQueryIntent.STATE_UPDATE_LATEST, stateReceipt.intent());
        assertTrue(stateReceipt.supersededStateCount() >= 1);
        assertTrue(stateReceipt.renderedEventGraphBlock().contains("[SUPERSEDED]"));
        assertTrue(stateReceipt.renderedEventGraphBlock().contains("[LATEST_AUTHORITATIVE_STATE]"));

        // 2. 枚举具名见证缺失审验
        List<ProvenanceAnnotatedSession> enumSessions = List.of(
                cal.annotateFullSessionOnce("w1",
                        "User: Last month I attended the wedding of Alice and Bob.",
                        "2023/02/01 (Wed) 10:00", refMs - 86400_000L * 40, refMs),
                cal.annotateFullSessionOnce("w2",
                        "User: Today I attended the wedding of Carol and Dan.",
                        "2023/03/01 (Wed) 10:00", refMs - 86400_000L * 10, refMs)
        );
        var enumReceipt = ceg.buildChronologicalEventGraph(
                "req-ceg-enum",
                "How many weddings did I attend?",
                null,
                enumSessions,
                LocalDate.of(2023, 3, 15),
                12
        );
        var witnessAudit = ceg.auditAndCompleteEnumerationWitnesses(
                enumReceipt, "How many weddings did I attend?", "Final Answer: 2", "", new FullEvidenceVault()
        );
        assertTrue(witnessAudit.witnessOmittedDetected());
        assertTrue(witnessAudit.distinctWitnesses().size() >= 2);
    }
}

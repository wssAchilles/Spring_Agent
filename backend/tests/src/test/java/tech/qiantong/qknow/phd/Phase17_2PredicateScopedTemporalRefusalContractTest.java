package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.verification.PremiseGroundingAuditor;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.DeAliasedTemporalAnchorResolver;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.PredicateScopedTemporalBinder;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.ProvenanceAnnotatedSession;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.SpeakerProvenanceCalendarEngine;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 17.2 (H-NSCDS v12, PST-CR) 事件谓词作用域时序绑定与完整证据对比前提拒识单测。
 */
class Phase17_2PredicateScopedTemporalRefusalContractTest {

    @Test
    void bindsImmediateJustGotBackEventAndQuarantinesUnrelatedSameSessionDate() {
        SpeakerProvenanceCalendarEngine calendarEngine = new SpeakerProvenanceCalendarEngine(new DeAliasedTemporalAnchorResolver());
        PredicateScopedTemporalBinder binder = new PredicateScopedTemporalBinder();

        String sessionText = "User: I had a wonderful birthday dinner at a bistro a month ago.\n"
                + "User: Also, I just got back from the 'Summer Nights' festival today and loved the stage lights!\n"
                + "Assistant: That sounds amazing! When was the festival held?";
        long refMs = System.currentTimeMillis();
        ProvenanceAnnotatedSession session = calendarEngine.annotateFullSessionOnce(
                "session_07", sessionText, "2023/05/15 (Mon) 18:00", refMs - 86400_000L * 14L, refMs
        );

        LocalDate refDate = LocalDate.of(2023, 5, 29);
        var receipt = binder.bindAndRenderScopedLedger(
                "req-pst-1",
                "How many days ago did I attend the 'Summer Nights' festival?",
                null,
                List.of(session),
                refDate,
                4
        );

        assertEquals(1, receipt.immediateEventsAnchored());
        assertEquals(1, receipt.matchedEntries().size());
        assertEquals("2023-05-15", receipt.matchedEntries().get(0).resolvedIsoDate());
        assertEquals(14L, receipt.matchedEntries().get(0).exactDaysFromRef());
        assertTrue(receipt.unrelatedEventsQuarantined() >= 1);
        assertTrue(receipt.renderedScopedLedgerBlock().contains("scope_isolated=\"true\""));
        assertTrue(receipt.renderedScopedLedgerBlock().contains("2023-05-15 | 14d (2 weeks)"));
        assertFalse(receipt.renderedScopedLedgerBlock().contains("2023-04-15"),
                "同会话无关事件 birthday dinner a month ago 不得串线进入目标台账");

        // 无作用域匹配时不注入噪声裸台账
        var unrelatedQueryReceipt = binder.bindAndRenderScopedLedger(
                "req-pst-2",
                "What piano concerto did I practice in Vienna?",
                null,
                List.of(session),
                refDate,
                4
        );
        assertEquals("", unrelatedQueryReceipt.renderedScopedLedgerBlock());
    }

    @Test
    void enforcesContrastivePremiseRefusalAndSmcaWhitelistApproval() {
        PremiseGroundingAuditor auditor = new PremiseGroundingAuditor();
        SafeMonotonicCompositionArbiter arbiter = new SafeMonotonicCompositionArbiter();

        String question = "Where did I play table tennis last weekend?";
        String fullVaultText = "Session 1: I love sports and played singles tennis with Sam at the park.\n"
                + "Session 2: We bought new shoes for hiking.";
        var report = auditor.auditPremiseGrounding(
                question,
                fullVaultText,
                "The information provided is not enough.",
                2,
                2
        );

        assertTrue(report.topicShiftRiskDetected());
        assertTrue(report.abstentionJustified());
        assertTrue(report.contrastiveRefusalRequired());
        assertEquals(
                "The information provided is not enough. You mentioned tennis but not table tennis.",
                report.canonicalContrastiveRefusal()
        );

        var arb = arbiter.arbitrateSurfaceProjection(
                "req-pst-refusal",
                question,
                "The information provided is not enough.",
                report.canonicalContrastiveRefusal(),
                List.of("PREMISE_CONTRASTIVE_REFUSAL_EXPANDED"),
                true
        );
        assertTrue(arb.accepted());

        // 校验 "The information provided is insufficient—..." 显式拒识识别与标准对比句式规范
        String insufficientVariant = "The information provided is insufficient—the conversations mention playing tennis, not that.";
        assertTrue(PremiseGroundingAuditor.isExplicitAbstention(insufficientVariant));
        var report2 = auditor.auditPremiseGrounding(question, fullVaultText, insufficientVariant, 2, 2);
        assertTrue(report2.abstentionJustified());
        assertTrue(report2.contrastiveRefusalRequired());
        assertEquals(
                "The information provided is not enough. You mentioned tennis but not table tennis.",
                report2.canonicalContrastiveRefusal()
        );
    }
}

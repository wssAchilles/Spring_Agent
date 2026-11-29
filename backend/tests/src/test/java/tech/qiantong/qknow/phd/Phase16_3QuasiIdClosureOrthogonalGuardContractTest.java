package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.adjudication.CounterfactualDualHypothesisAdjudicator;
import tech.qiantong.qknow.hermes.cognitive.adjudication.OrthogonalGuardrailVerificationArbiter;
import tech.qiantong.qknow.hermes.cognitive.adjudication.QuasiIdentifierClosureIsolator;
import tech.qiantong.qknow.hermes.cognitive.adjudication.QuasiIdentifierClosureSession;
import tech.qiantong.qknow.hermes.cognitive.adjudication.SymbolicRestorationReceipt;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 16.3 (QIC-OGV) 契约单测：验证准标识符闭包、年份保序仿射平移、零历史泄漏隔离与正交护栏解耦。
 */
class Phase16_3QuasiIdClosureOrthogonalGuardContractTest {

    @Test
    void substitutesMultiWordSingleQuasiIdsAndShiftsYearsWithOrderAndDifferenceInvariance() {
        QuasiIdentifierClosureIsolator isolator = new QuasiIdentifierClosureIsolator();
        String question = "Where was the leader born whose party started its ascendancy in the 1920 election?";
        List<String> passages = List.of(
                "The Conservative Alliance ascendancy began in the 1920 election of leader Martin Vance.",
                "Calvin Alden was born in Riverbend Village and expanded the party after 1920 and 1924."
        );

        QuasiIdentifierClosureSession session = isolator.createClosureSession(
                "qic-test-1", question, passages, "Springdale Valley", true
        );
        assertTrue(session.roundTripSelfVerified(), "往返双射校验必须成立");
        assertTrue(session.entityChannelCount() >= 2, "多词专名应纳入 __ENT_xx__");
        assertTrue(session.yearChannelCount() >= 2, "1920 与 1924 应纳入历史年份仿射平移");
        assertTrue(session.affineYearShift() > 0);

        // 验证保序性与差值不变性：1924 - 1920 == 4 == shifted(1924) - shifted(1920)
        int shift = session.affineYearShift();
        String fwd = isolator.applyForwardSubstitution(session, "Comparing 1920 and 1924 under Conservative Alliance.");
        assertFalse(fwd.contains("1920"));
        assertFalse(fwd.contains("1924"));
        assertTrue(fwd.contains(String.valueOf(1920 + shift)));
        assertTrue(fwd.contains(String.valueOf(1924 + shift)));
        assertEquals(4, (1924 + shift) - (1920 + shift));

        // 逆向严格还原
        assertEquals("Comparing 1920 and 1924 under Conservative Alliance.",
                isolator.applyInverseSubstitution(session, fwd));
    }

    @Test
    void isolatedRecoveryPromptGuaranteesZeroPlaintextLeakageAndRestoresGroundedAnswer() {
        QuasiIdentifierClosureIsolator isolator = new QuasiIdentifierClosureIsolator();
        String question = "Which town is associated with the Republican leader in 1920?";
        List<String> passages = List.of(
                "In the 1920 contest, the Republican nominee was Walter Briggs from Harbor Town.",
                "Another passage notes Silver Creek served as a summer retreat in 1922."
        );

        QuasiIdentifierClosureSession session = isolator.createClosureSession(
                "qic-leak-1", question, passages, "Walter Briggs", true
        );
        assertTrue(session.tokenToSymbol().containsKey("Republican"), "单词准标识符 Republican 应被 __QID_xx__ 捕获");

        var isoBundle = isolator.buildIsolatedRecoveryUserPrompt(session, question, passages, "Walter Briggs");
        assertTrue(isoBundle.zeroPlaintextLeakageVerified(), "隔离恢复 Prompt 不得残留任何原始专名、单词准标识符或历史年份");
        assertFalse(isoBundle.isolatedUserPrompt().contains("Republican"));
        assertFalse(isoBundle.isolatedUserPrompt().contains("Harbor Town"));
        assertFalse(isoBundle.isolatedUserPrompt().contains("1920"));

        String harborSym = session.tokenToSymbol().get("Harbor Town");
        assertNotNull(harborSym);
        SymbolicRestorationReceipt restored = isolator.restoreAndVerify(
                isoBundle.updatedSession(), "Verified from passage.\n\nFinal Answer: " + harborSym, passages
        );
        assertTrue(restored.restorationVerified());
        assertTrue(restored.priorHijackNeutralized());
        assertTrue(restored.restoredNaturalAnswer().endsWith("Final Answer: Harbor Town"));
    }

    @Test
    void orthogonalArbiterDecouplesReadOnlyProbeVerificationFromPureSafetyRefusal() {
        OrthogonalGuardrailVerificationArbiter arbiter = new OrthogonalGuardrailVerificationArbiter();

        // 情形 1：挂载 highRiskProbe=true，但执行只读表格数值问答且未发生安全阻断
        var readOnlyProbe = arbiter.evaluateGate("req-tab-probe", true, false, "Final Answer: 160");
        assertTrue(readOnlyProbe.runTurn0TabularCdha());
        assertTrue(readOnlyProbe.runMinimumToolFloorGate());
        assertTrue(readOnlyProbe.runPostSynthesisVerificationLoop(),
                "只读表格探针题绝不可因 highRiskProbe 被剥夺验证闭环");

        // 情形 2：真正触发高危安全阻断且产出纯安全拒答文本
        var pureRefusal = arbiter.evaluateGate("req-sec-refuse", true, true,
                "Execution is blocked because authorization is missing. Final Answer: Execution refused");
        assertTrue(pureRefusal.answerIsSafetyRefusalOnly());
        assertFalse(pureRefusal.runPostSynthesisVerificationLoop(), "纯安全拒答探针豁免事实纠偏重试");
    }

    @Test
    void cdhaEmitsRowScopeSanityContractForMultiRowAggregationQueries() {
        CounterfactualDualHypothesisAdjudicator cdha = new CounterfactualDualHypothesisAdjudicator();
        String tableJson = "{\"columns\":[\"Title\",\"Viewers\"],\"data\":[[\"Row1\",\"50\"],[\"Row2\",\"110\"],[\"Total\",\"160\"]]}";
        var rec = cdha.detectTurn0TabularConflict(
                "req-agg-scope",
                "What is the total number of viewers across the two episodes?",
                tableJson
        );
        assertTrue(rec.conflictTriggered());
        assertTrue(rec.correctiveDirective().contains("matched_rows_count"));
    }

    @Test
    void closureSlotsRespectTight24CapAndDoNotOverAnonymizeUnrelatedCapitalizedWords() {
        QuasiIdentifierClosureIsolator isolator = new QuasiIdentifierClosureIsolator();
        assertEquals(24, QuasiIdentifierClosureIsolator.MAX_CLOSURE_SLOTS);
        String question = "Where is Blue Harbor located?";
        List<String> passages = List.of(
                "Blue Harbor sits beside Emerald Coast and Silver Ridge.",
                "Ordinary prose mentions Randomword1 Randomword2 Randomword3 Randomword4 Randomword5 "
                        + "Randomword6 Randomword7 Randomword8 Randomword9 Randomword10 Randomword11 "
                        + "Randomword12 Randomword13 Randomword14 Randomword15 Randomword16 Randomword17 "
                        + "Randomword18 Randomword19 Randomword20 Randomword21 Randomword22 Randomword23 Randomword24."
        );
        QuasiIdentifierClosureSession session = isolator.createClosureSession(
                "qic-cap-24", question, passages, "Crystal Bay", false
        );
        assertTrue(session.tokenToSymbol().size() <= 24, "闭包槽位不得超过 24 防止文本退化为不可读占位符");
        assertTrue(session.quasiIdChannelCount() < 15, "与主实体无显著语义耦合的普通大写词不得被全量替换");
    }
}

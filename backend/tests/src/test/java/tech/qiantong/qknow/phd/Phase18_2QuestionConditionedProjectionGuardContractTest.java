package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.projection.AnswerSurfaceContract;
import tech.qiantong.qknow.hermes.cognitive.projection.FormalAnswerProjectionEngine;
import tech.qiantong.qknow.hermes.cognitive.projection.FullEvidenceVault;
import tech.qiantong.qknow.hermes.cognitive.projection.QuestionConditionedProjectionGuard;
import tech.qiantong.qknow.hermes.cognitive.verification.QuestionRequirementSpecCompiler;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 18.2 (H-NSCDS v13, QCA-PG) 问句容器前缀差集、多段缩写句点、地理全称、事件窗口日期消歧与幂等单测。
 */
class Phase18_2QuestionConditionedProjectionGuardContractTest {

    @Test
    void subtractsEntailedContainerPrefixAndPreservesIdempotence() {
        QuestionConditionedProjectionGuard guard = new QuestionConditionedProjectionGuard();
        FormalAnswerProjectionEngine fasap = new FormalAnswerProjectionEngine();
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler();
        SafeMonotonicCompositionArbiter smca = new SafeMonotonicCompositionArbiter();

        String q = "In what category did the stage production win the Drama Desk Award?";
        AnswerSurfaceContract contract = fasap.compileContract(q, specCompiler.compile(q), null);
        FullEvidenceVault vault = new FullEvidenceVault();
        vault.recordCorpusPassages(List.of(
                "The production won the Drama Desk Award for Outstanding Lighting Design in 2016."
        ));

        var rec = guard.projectQuestionConditioned(
                "req-q1", contract,
                "Verified award match.\nFinal Answer: Drama Desk Award for Outstanding Lighting Design",
                "The award won was Drama Desk Award for Outstanding Lighting Design.",
                vault, false
        );
        assertTrue(rec.repaired());
        assertEquals("Outstanding Lighting Design", rec.projectedFinalSpan());
        assertTrue(rec.defectCodes().contains("QCAPG_CONTAINER_PREFIX_SUBTRACTED"));

        assertTrue(smca.arbitrateSurfaceProjection(
                "req-q1", q, rec.rawFinalSpan(), rec.projectedFinalSpan(),
                rec.defectCodes(), rec.dualGroundedInVault()
        ).accepted());

        // 幂等性校验：Pi(Pi(y)) == Pi(y)
        var recIdempotent = guard.projectQuestionConditioned(
                "req-q1-idem", contract, rec.repairedFullOutput(), "", vault, true
        );
        assertFalse(recIdempotent.repaired());
        assertEquals("Outstanding Lighting Design", recIdempotent.projectedFinalSpan());
    }

    @Test
    void restoresMultiSegmentAbbreviationDotsAndCanonicalFullGeoFormWithYRefImmunity() {
        QuestionConditionedProjectionGuard guard = new QuestionConditionedProjectionGuard();
        FormalAnswerProjectionEngine fasap = new FormalAnswerProjectionEngine();
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler();
        SafeMonotonicCompositionArbiter smca = new SafeMonotonicCompositionArbiter();

        // 1. D.C. 多段缩写末点恢复
        String capitalQ = "Where is the federal headquarters located?";
        AnswerSurfaceContract capitalContract = fasap.compileContract(capitalQ, specCompiler.compile(capitalQ), null);
        FullEvidenceVault dcVault = new FullEvidenceVault();
        dcVault.recordCorpusPassages(List.of("The organization is headquartered in Washington, D.C."));

        var dcRec = guard.projectQuestionConditioned(
                "req-q2", capitalContract, "Final Answer: Washington, D.C", "", dcVault, false
        );
        assertTrue(dcRec.repaired());
        assertEquals("Washington, D.C.", dcRec.projectedFinalSpan());
        assertTrue(smca.arbitrateSurfaceProjection(
                "req-q2", capitalQ, dcRec.rawFinalSpan(), dcRec.projectedFinalSpan(),
                dcRec.defectCodes(), dcRec.dualGroundedInVault()
        ).accepted());

        // 2. 保守唯一地理全称闭合
        String geoQ = "Where were the winter games hosted?";
        AnswerSurfaceContract geoContract = fasap.compileContract(geoQ, specCompiler.compile(geoQ), null);
        FullEvidenceVault geoVault = new FullEvidenceVault();
        geoVault.recordCorpusPassages(List.of("The winter games were hosted in Sochi, Russia in 2014."));

        var geoRec = guard.projectQuestionConditioned(
                "req-q3", geoContract, "Games held in Sochi, Russia.\nFinal Answer: Sochi", "", geoVault, true
        );
        assertTrue(geoRec.repaired());
        assertEquals("Sochi, Russia", geoRec.projectedFinalSpan());
        assertTrue(geoRec.postBcbtPass());

        // 3. y_references 绝对免疫
        String chartQ = "Predict the values for y_references in the chart.";
        AnswerSurfaceContract chartContract = fasap.compileContract(chartQ, specCompiler.compile(chartQ), null);
        var chartRec = guard.projectQuestionConditioned(
                "req-chart", chartContract, "Final Answer: y_references = [[10, 20, 30]]", "", geoVault, false
        );
        assertFalse(chartRec.repaired());
        assertEquals("NONE", chartRec.appliedOperator());
    }

    @Test
    void disambiguatesCompetingDatesViaEventCooccurrenceWindowAndPresentTenseLatestEdition() {
        QuestionConditionedProjectionGuard guard = new QuestionConditionedProjectionGuard();
        FormalAnswerProjectionEngine fasap = new FormalAnswerProjectionEngine();
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler();

        String q = "When is the all-star game of the baseball league played?";
        AnswerSurfaceContract dateContract = fasap.compileContract(q, specCompiler.compile(q), null);
        assertTrue(dateContract.requiresExactCalendarDate());

        FullEvidenceVault vault = new FullEvidenceVault();
        vault.recordCorpusPassages(List.of(
                "The 2016 all-star game of the baseball league was played on July 12, 2016 in San Diego.",
                "The 2017 all-star game of the baseball league was played on July 11, 2017 in Miami."
        ));

        var rec = guard.projectQuestionConditioned(
                "req-q4", dateContract, "Final Answer: July", "The game happens in July.", vault, true
        );
        assertTrue(rec.repaired());
        assertEquals("July 11, 2017", rec.projectedFinalSpan());
        assertTrue(rec.defectCodes().contains("QCAPG_EVENT_DATE_DISAMBIGUATED"));
    }
}

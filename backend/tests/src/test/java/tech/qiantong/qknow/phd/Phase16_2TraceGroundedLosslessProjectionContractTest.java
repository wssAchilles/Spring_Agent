package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.projection.AnswerSurfaceContract;
import tech.qiantong.qknow.hermes.cognitive.projection.BidirectionalLosslessProjector;
import tech.qiantong.qknow.hermes.cognitive.projection.BidirectionalProjectionReceipt.ProjectionRepairOperator;
import tech.qiantong.qknow.hermes.cognitive.projection.FormalAnswerProjectionEngine;
import tech.qiantong.qknow.hermes.cognitive.projection.FullEvidenceVault;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 16.2 (TGL-AP) 契约单测：验证 FullEvidenceVault 零截断与左修饰/时长副词/主语回声/红线保护。
 */
class Phase16_2TraceGroundedLosslessProjectionContractTest {

    @Test
    void fullEvidenceVaultPreservesPassagesBeyondLegacy300CharTruncation() {
        FullEvidenceVault vault = new FullEvidenceVault();
        String longToolOutput = "Preamble summary text ".repeat(30)
                + "During that era the authoritative chronicle was written in Classical Aramaic rather than modern dialect.";
        assertTrue(longToolOutput.length() > 600);
        vault.recordToolOutput("read_passage_chunk", longToolOutput);

        assertTrue(vault.containsNormalized("Classical Aramaic"));
        assertTrue(vault.totalStoredChars() >= longToolOutput.length());
    }

    @Test
    void recoversLeftProperModifierWhenUniquelyDualGroundedAndAbstainsOnAmbiguity() {
        FormalAnswerProjectionEngine fasap = new FormalAnswerProjectionEngine();
        BidirectionalLosslessProjector projector = new BidirectionalLosslessProjector();
        String q = "What language did the scholar compose the treatise in?";
        AnswerSurfaceContract contract = fasap.compileContract(q, null, null);

        FullEvidenceVault vault = new FullEvidenceVault();
        vault.recordToolOutput("read_passage_chunk",
                "Filler text. ".repeat(35) + "Historical records show the manuscript was composed in Classical Aramaic.");

        String collapsedOut = "The author worked during the late antiquity period and wrote the treatise in Classical Aramaic.\n\nFinal Answer: Aramaic";
        var rec = projector.auditAndProject("r-left-1", contract, collapsedOut, "", vault);

        assertTrue(rec.repaired());
        assertEquals(ProjectionRepairOperator.LEFT_MODIFIER_RECOVERY, rec.appliedOperator());
        assertEquals("Classical Aramaic", rec.projectedFinalSpan());
        assertTrue(rec.unitSphereDriftSquared() <= BidirectionalLosslessProjector.MAX_UNIT_SPHERE_DRIFT_SQUARED);

        // 通过 SMCA 单调白名单校验
        SafeMonotonicCompositionArbiter smca = new SafeMonotonicCompositionArbiter();
        var arb = smca.arbitrateSurfaceProjection("r-left-1", q, rec.rawFinalSpan(), rec.projectedFinalSpan(),
                rec.defectCodes(), rec.dualGroundedInBodyAndVault());
        assertTrue(arb.accepted());

        // 若正文存在多候选左修饰语（歧义）则保守不改写
        vault.recordToolOutput("read_passage_chunk", "Later passages also mention Imperial Aramaic.");
        String ambiguousOut = "Some scribes used Imperial Aramaic while the court used Classical Aramaic.\n\nFinal Answer: Aramaic";
        var ambRec = projector.auditAndProject("r-left-amb", contract, ambiguousOut, "", vault);
        assertFalse(ambRec.repaired(), "多候选歧义时必须保守保持原答案");
    }

    @Test
    void restoresMissingRelativeAgoAdverbAndDurationUnitFromQuestionContract() {
        FormalAnswerProjectionEngine fasap = new FormalAnswerProjectionEngine();
        BidirectionalLosslessProjector projector = new BidirectionalLosslessProjector();
        FullEvidenceVault vault = new FullEvidenceVault();
        vault.recordToolOutput("batch_read_passages", "Visited the museum on July 15; elapsed interval is 21 days (3 weeks).");

        // 1. 相对副词 ago 丢失修复
        String qAgo = "How many weeks ago did you visit the modern art museum?";
        var contractAgo = fasap.compileContract(qAgo, null, null);
        assertTrue(contractAgo.requiresRelativeAgoAdverb());
        String outMissingAgo = "From the reference date, the trip happened 3 weeks ago.\n\nFinal Answer: 3 weeks";
        var recAgo = projector.auditAndProject("r-ago", contractAgo, outMissingAgo, "", vault);
        assertTrue(recAgo.repaired());
        assertEquals(ProjectionRepairOperator.TEMPORAL_UNIT_ADVERB_RESTORE, recAgo.appliedOperator());
        assertEquals("3 weeks ago", recAgo.projectedFinalSpan());

        // 2. 时长单位 days 丢失修复
        String qDays = "How many days elapsed between the two conferences?";
        var contractDays = fasap.compileContract(qDays, null, null);
        assertEquals("days", contractDays.requiredDurationUnit());
        String outMissingUnit = "Counting between the two dates yields 21 days.\n\nFinal Answer: 21";
        var recDays = projector.auditAndProject("r-days", contractDays, outMissingUnit, "", vault);
        assertTrue(recDays.repaired());
        assertEquals("21 days", recDays.projectedFinalSpan());
    }

    @Test
    void detectsSubjectEchoInversionAndRepairsGroundedPredicateWithoutTouchYReferences() {
        FormalAnswerProjectionEngine fasap = new FormalAnswerProjectionEngine();
        BidirectionalLosslessProjector projector = new BidirectionalLosslessProjector();
        FullEvidenceVault vault = new FullEvidenceVault();
        vault.recordToolOutput("search_hippocampal_graph",
                "Aloria was renamed Solaris, which the consortium ranked as the leading coastal trade hub.");

        String qSubj = "What did the consortium rank Solaris as?";
        var contract = fasap.compileContract(qSubj, null, null);
        assertTrue(contract.questionKnownSubjects().stream().anyMatch(s -> s.equalsIgnoreCase("Solaris")));

        String echoedOut = "Solaris was ranked by the consortium as the leading coastal trade hub.\n\nFinal Answer: Solaris";
        var rec = projector.auditAndProject("r-subj", contract, echoedOut, "", vault);
        assertTrue(rec.subjectEchoInversionDetected());
        assertTrue(rec.repaired());
        assertEquals(ProjectionRepairOperator.SUBJECT_ECHO_SLOT_REPAIR, rec.appliedOperator());
        assertEquals("leading coastal trade hub", rec.projectedFinalSpan());

        // y_references 绝对免疫红线检查
        String qChart = "Plot the chart and output y_references = [[...]].";
        var chartContract = fasap.compileContract(qChart, null, null);
        String chartOut = "Computed array.\n\nFinal Answer: y_references = [[183, 838, 232]]";
        var chartRec = projector.auditAndProject("r-yref", chartContract, chartOut, "", vault);
        assertFalse(chartRec.repaired());
        assertEquals("y_references = [[183, 838, 232]]", chartRec.projectedFinalSpan());
    }

    @Test
    void canonicalizesSurfaceNoiseWithoutTouchingGeographicParensOrSeriesOrder() {
        FormalAnswerProjectionEngine fasap = new FormalAnswerProjectionEngine();
        BidirectionalLosslessProjector projector = new BidirectionalLosslessProjector();
        SafeMonotonicCompositionArbiter smca = new SafeMonotonicCompositionArbiter();
        FullEvidenceVault vault = new FullEvidenceVault();
        vault.recordToolOutput("compute_table_metric",
                "School of Saint Anthony SSA Seagulls scored 66.25. University of South Carolina won 10 championships. In a shoe rack in my closet. Kayin State Hluttaw has 6 of 14 MPs (42.86%).");

        // 1. y_references 混入叙述文字时无损抽出纯序列，并通过 SMCA 护栏 1 放行
        String qChart = "Plot the pie chart of species counts and return y_references = [[...]].";
        var chartContract = fasap.compileContract(qChart, null, null);
        String noisyChart = "Breakdown verified.\n\nFinal Answer: Pie chart uses Amphibians 183, Birds 838, Mammals 232; y_references = [[183, 838, 232]]";
        var chartRec = projector.auditAndProject("r-noise-chart", chartContract, noisyChart, "", vault);
        assertTrue(chartRec.repaired());
        assertEquals(ProjectionRepairOperator.SURFACE_NOISE_CANONICALIZATION, chartRec.appliedOperator());
        assertEquals("y_references = [[183, 838, 232]]", chartRec.projectedFinalSpan());
        assertTrue(smca.arbitrateSurfaceProjection("r-noise-chart", qChart, chartRec.rawFinalSpan(),
                chartRec.projectedFinalSpan(), chartRec.defectCodes(), chartRec.dualGroundedInBodyAndVault()).accepted());

        // 2. 统计解释括号与破折号百分比无损剥离，但地理实体括号绝对保留
        String qTeam = "Which team has the highest average skill score?";
        var teamContract = fasap.compileContract(qTeam, null, null);
        String noisyTeam = "Verified across 6 teams.\n\nFinal Answer: School of Saint Anthony SSA Seagulls (Average Skill Score 66.25)";
        var teamRec = projector.auditAndProject("r-noise-team", teamContract, noisyTeam, "", vault);
        assertTrue(teamRec.repaired());
        assertEquals("School of Saint Anthony SSA Seagulls", teamRec.projectedFinalSpan());
        assertTrue(smca.arbitrateSurfaceProjection("r-noise-team", qTeam, teamRec.rawFinalSpan(),
                teamRec.projectedFinalSpan(), teamRec.defectCodes(), teamRec.dualGroundedInBodyAndVault()).accepted());

        String qChamp = "Which university won more national championships?";
        var champContract = fasap.compileContract(qChamp, null, null);
        String noisyChamp = "Final Answer: University of South Carolina (10 national championships vs. Clemson's 5)";
        var champRec = projector.auditAndProject("r-noise-champ", champContract, noisyChamp, "", vault);
        assertTrue(champRec.repaired());
        assertEquals("University of South Carolina", champRec.projectedFinalSpan());

        String qGeo = "In which city is the resort located?";
        var geoContract = fasap.compileContract(qGeo, null, null);
        String geoOut = "Located in Paradise, Nevada (Las Vegas).\n\nFinal Answer: Paradise, Nevada (Las Vegas)";
        var geoRec = projector.auditAndProject("r-geo-keep", geoContract, geoOut, "", vault);
        assertFalse(geoRec.repaired(), "纯地理括号实体绝不可被剥离");

        // 3. 相关性长小数与括号行注规整为 2 位小数
        String qCorr = "What is the Pearson correlation between X and Y?";
        var corrContract = fasap.compileContract(qCorr, null, null);
        String noisyCorr = "Final Answer: Weak positive correlation, 0.4906487 (Pearson r; 16 matched rows).";
        var corrRec = projector.auditAndProject("r-noise-corr", corrContract, noisyCorr, "", vault);
        assertTrue(corrRec.repaired());
        assertEquals("Weak positive correlation, 0.49", corrRec.projectedFinalSpan());

        // 4. 短答案末尾孤立句号剥离 & 缩写 U.S. 保护
        String qLoc = "Where do I store my running shoes?";
        var locContract = fasap.compileContract(qLoc, null, null);
        String noisyLoc = "Final Answer: In a shoe rack in my closet.";
        var locRec = projector.auditAndProject("r-noise-dot", locContract, noisyLoc, "", vault);
        assertTrue(locRec.repaired());
        assertEquals("In a shoe rack in my closet", locRec.projectedFinalSpan());

        String abbrOut = "Final Answer: U.S.";
        var abbrRec = projector.auditAndProject("r-abbr-keep", fasap.compileContract("Which country?", null, null), abbrOut, "", vault);
        assertFalse(abbrRec.repaired(), "U.S. 等标准缩写结尾句号不可剥离");
    }
}

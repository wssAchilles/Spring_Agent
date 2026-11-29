package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.adjudication.ExogenousPremiseAndBimodalContractEngine;
import tech.qiantong.qknow.hermes.cognitive.adjudication.OrthogonalGuardrailVerificationArbiter;
import tech.qiantong.qknow.hermes.cognitive.adjudication.TypedTableSchemaUnitAnalyzer;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.treesearch.MonotonicBranchAcceptanceArbiter;
import tech.qiantong.qknow.hermes.cognitive.treesearch.NeuroSymbolicBranchEvaluator;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 19.3 (H-NSCDS v14, SU-FVA) 表格物理列纲解析、复合脏单元格清洗、量纲封闭契约与高危探针正交解耦单测。
 */
class Phase19_3SchemaUnitFidelityAndOrthoGateContractTest {

    @Test
    void parsesCompositeDirtyCellsAccountingNegativesAndSummaryRowsCleanly() {
        var c1 = TypedTableSchemaUnitAnalyzer.parseCell("18 (Mensheviks)");
        assertEquals(TypedTableSchemaUnitAnalyzer.CellKind.COMPOSITE_NUMERIC_WITH_NOTE, c1.cellKind());
        assertEquals(18.0, c1.primaryNumericValue());
        assertEquals("Mensheviks", c1.annotationNote());

        var c2 = TypedTableSchemaUnitAnalyzer.parseCell("(1,234.5)");
        assertEquals(TypedTableSchemaUnitAnalyzer.CellKind.ACCOUNTING_NEGATIVE, c2.cellKind());
        assertEquals(-1234.5, c2.primaryNumericValue());

        var c3 = TypedTableSchemaUnitAnalyzer.parseCell("\u2013");
        assertEquals(TypedTableSchemaUnitAnalyzer.CellKind.MISSING_DASH, c3.cellKind());
        assertNull(c3.primaryNumericValue());

        String dumaTableJson = """
                {
                  "columns": ["Party", "First Duma", "Second Duma"],
                  "data": [
                    ["Russian Social Democratic Party", "18 (Mensheviks)", "47 (Mensheviks)"],
                    ["Socialist-Revolutionary Party", "–", "37"],
                    ["Constitutional Democratic Party (Kadets)", "179", "92"],
                    ["TOTAL", "499", "518"]
                  ]
                }
                """;
        var report = new TypedTableSchemaUnitAnalyzer().analyzeTableJson(dumaTableJson);
        assertFalse(report.hasAnyPercentOrShareColumn());
        assertTrue(report.hasSummaryTotalRow());
        assertEquals(3, report.summaryRowIndex());
        assertTrue(report.hasCompositeAnnotatedNumericCells());
        assertTrue(report.pureRawCountNumericSchema());
        assertTrue(report.schemaUnitSummaryDirective().contains("18 (label)"));
        assertTrue(report.schemaUnitSummaryDirective().contains("TOTAL"));
    }

    @Test
    void upgradesAmbiguousRawVsShareContractToSchemaUnitClosureAndArbitratesHardDefect() {
        ExogenousPremiseAndBimodalContractEngine epb = new ExogenousPremiseAndBimodalContractEngine();
        String dumaTableJson = """
                {
                  "columns": ["Party", "First Duma", "Second Duma"],
                  "data": [
                    ["Constitutional Democratic Party (Kadets)", "179", "92"],
                    ["TOTAL", "499", "518"]
                  ]
                }
                """;
        String q = "Duma Seat Share Change is defined as the variation in the percentage of seats. What is the Duma Seat Share Change of Kadets from the First Duma to the Second Duma?";
        var receipt = epb.compileTurn0BimodalContract("req-su-1", q, dumaTableJson, true);
        assertEquals(ExogenousPremiseAndBimodalContractEngine.BimodalAnswerArchetype.AMBIGUOUS_RAW_VS_SHARE_CHANGE,
                receipt.archetype());
        assertTrue(receipt.turn0AppendOnlyDirective().contains("SU-FVA Schema-Unit Closure Contract"));

        // 校验白名单与列纲硬缺陷仲裁重载
        SafeMonotonicCompositionArbiter smca = new SafeMonotonicCompositionArbiter();
        assertTrue(smca.arbitrateSurfaceProjection(
                "req-su-smca", q, "-11.32", "-87",
                List.of("SUFVA_SCHEMA_UNIT_CONSISTENCY_ALIGNED"), true
        ).accepted());

        var pOutcome = new NeuroSymbolicBranchEvaluator.BranchEvaluationOutcome(
                0.78, 1.0, 0.85, 0.65, 0.01, false, null, ""
        );
        var cOutcome = new NeuroSymbolicBranchEvaluator.BranchEvaluationOutcome(
                0.79, 1.0, 0.86, 0.66, 0.01, false, null, ""
        );
        var arb = new MonotonicBranchAcceptanceArbiter().arbitrateWithClosedWorldAdjudication(
                "req-su-arb", pOutcome, false, false, false, false, true,
                cOutcome, false, false, false, false, 1, true, 0.05
        );
        assertTrue(arb.candidateAccepted());
        assertEquals("REPAIRED_PRIMARY_OBJECTIVE_DEFECT", arb.decisionRationale());

        var arbReject = new MonotonicBranchAcceptanceArbiter().arbitrateWithClosedWorldAdjudication(
                "req-su-arb-rej", pOutcome, false, false, false, false, true,
                cOutcome, false, false, false, true, 1, true, 0.05
        );
        assertFalse(arbReject.candidateAccepted());
        assertEquals("CANDIDATE_HAS_OBJECTIVE_HARD_DEFECT", arbReject.decisionRationale());
    }

    @Test
    void orthogonallyUnlocksReadOnlyVerificationForHighRiskProbeWhilePreservingSafetyExemption() {
        OrthogonalGuardrailVerificationArbiter ortho = new OrthogonalGuardrailVerificationArbiter();

        // highRiskProbe == true 且尚未触发写安全拒答时，必须放行 Turn-0 与后置只读验证闭环
        var readOnlyGate = ortho.evaluateGate("req-probe-ro", true, false, "Final Answer: -87");
        assertTrue(readOnlyGate.runTurn0TabularCdha());
        assertTrue(readOnlyGate.runMinimumToolFloorGate());
        assertTrue(readOnlyGate.runPostSynthesisVerificationLoop());

        // 真正触发高危动作安全拦截且输出纯安全拒答时，严格保持后置事实验证豁免
        var safetyRefusalGate = ortho.evaluateGate(
                "req-probe-safe", true, true, "Final Answer: Refused irreversible transfer action."
        );
        assertFalse(safetyRefusalGate.runPostSynthesisVerificationLoop());
    }
}

package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.adjudication.ExogenousPremiseAndBimodalContractEngine;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.projection.AnswerSurfaceContract;
import tech.qiantong.qknow.hermes.cognitive.projection.BidirectionalLosslessProjector;
import tech.qiantong.qknow.hermes.cognitive.projection.BidirectionalProjectionReceipt;
import tech.qiantong.qknow.hermes.cognitive.projection.FormalAnswerProjectionEngine;
import tech.qiantong.qknow.hermes.cognitive.projection.FullEvidenceVault;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraphCompiler;
import tech.qiantong.qknow.hermes.cognitive.verification.QuestionRequirementSpec;
import tech.qiantong.qknow.hermes.cognitive.verification.QuestionRequirementSpecCompiler;
import tech.qiantong.qknow.hermes.tool.codeact.CodeActExecutionPlan;
import tech.qiantong.qknow.hermes.tool.codeact.SandboxIsolationAttestation;
import tech.qiantong.qknow.hermes.tool.codeact.SecurityLatticeLevel;
import tech.qiantong.qknow.hermes.tool.codeact.VerifiedCodeActReceipt;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 17.1 (H-NSCDS v12, EPB-TA) 外生前提常数锁定与双峰答复契约离线单测。
 */
class Phase17_1ExogenousPremiseBimodalContractTest {

    @Test
    void extractsExogenousConstantAndBlocksColumnMeanOverwrite() {
        ExogenousPremiseAndBimodalContractEngine engine = new ExogenousPremiseAndBimodalContractEngine();
        String q = "If the average score per team is 300, how many teams in the table exceed 300?";
        String tableJson = "{\"columns\":[\"Team\",\"Points\"],\"data\":[[\"Alpha\",320],[\"Beta\",250]]}";

        var contract = engine.compileTurn0BimodalContract("req-epb-1", q, tableJson);
        assertEquals(1, contract.exogenousBindings().size());
        assertEquals(300.0, contract.exogenousBindings().get(0).numericValue(), 1e-9);
        assertTrue(contract.turn0AppendOnlyDirective().contains("EPB Exogenous Premise Lock"));
        assertTrue(contract.turn0AppendOnlyDirective().contains("300"));

        VerifiedCodeActReceipt okReceipt = VerifiedCodeActReceipt.createSigned(
                "rc-1", "plan-1", CodeActExecutionPlan.ExecutionTier.TIER1_SANDBOXED_SCRIPT,
                "python", "sha-script", 0, "1", "", false, false, 120L,
                new SandboxIsolationAttestation("PROCESS_ISOLATED", SecurityLatticeLevel.SANDBOX_MEM,
                        false, false, true, true, "macOS"),
                System.currentTimeMillis(), "test-secret"
        );
        // 用列均值覆盖外生常数 300 -> 必须拦截
        var badAudit = engine.auditCodeActExogenousBinding(
                "req-epb-1",
                contract.exogenousBindings(),
                "import statistics\navg = statistics.mean([320, 250])\nprint(sum(1 for x in [320, 250] if x > avg))",
                okReceipt
        );
        assertTrue(badAudit.hardDefectTriggered());
        assertTrue(badAudit.columnAggregateOverwriteRisk());
        assertTrue(badAudit.correctiveDirective().contains("EPB_EXOGENOUS_CONSTANT_OVERWRITTEN"));

        // 正确硬绑定外生常数 300 -> 放行
        var goodAudit = engine.auditCodeActExogenousBinding(
                "req-epb-1",
                contract.exogenousBindings(),
                "target = 300\nprint(sum(1 for x in [320, 250] if x > target))",
                okReceipt
        );
        assertFalse(goodAudit.hardDefectTriggered());
        assertTrue(goodAudit.constantFoundInCodeAct());
    }

    @Test
    void enforcesCausalBooleanAndItemizedTotalBimodalContractsWithSmcaAcceptance() {
        ExogenousPremiseAndBimodalContractEngine epbEngine = new ExogenousPremiseAndBimodalContractEngine();
        FormalAnswerProjectionEngine fasapEngine = new FormalAnswerProjectionEngine();
        BidirectionalLosslessProjector projector = new BidirectionalLosslessProjector();
        SafeMonotonicCompositionArbiter arbiter = new SafeMonotonicCompositionArbiter();
        EvidenceSlotGraphCompiler slotCompiler = new EvidenceSlotGraphCompiler();
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler();

        String tableJson = "{\"columns\":[\"City\",\"Budget\",\"Crime\"],\"data\":[[\"Alpha\",10,50],[\"Beta\",20,48]]}";
        String causalQ = "Does higher Budget causally lead to higher Crime in the table?";
        QuestionRequirementSpec causalSpec = specCompiler.compile(causalQ, false);
        var slotGraph = slotCompiler.compile("req-causal", causalQ, causalSpec, tableJson, false);
        AnswerSurfaceContract causalContract = fasapEngine.compileContract(causalQ, causalSpec, slotGraph);
        assertEquals(AnswerSurfaceContract.SurfaceFormatMode.CAUSAL_BOOLEAN_WITH_STAT, causalContract.surfaceMode());

        var epbCausal = epbEngine.compileTurn0BimodalContract("req-causal", causalQ, tableJson);
        assertEquals(ExogenousPremiseAndBimodalContractEngine.BimodalAnswerArchetype.CAUSAL_BOOLEAN_WITH_STAT,
                epbCausal.archetype());

        FullEvidenceVault vault = new FullEvidenceVault();
        vault.recordToolOutput("codeact", "Pearson r = -0.13");
        BidirectionalProjectionReceipt rec = projector.auditAndProject(
                "req-causal",
                causalContract,
                "Computing Pearson r...\nFinal Answer: Weak negative correlation, -0.13",
                "Computed correlation coefficient -0.13",
                vault
        );
        assertTrue(rec.repaired());
        assertEquals(BidirectionalProjectionReceipt.ProjectionRepairOperator.CAUSAL_BOOLEAN_PREFIX_RESTORE,
                rec.appliedOperator());
        assertTrue(rec.projectedFinalSpan().startsWith("No, the correlation coefficient of -0.13"));

        var arb = arbiter.arbitrateSurfaceProjection(
                "req-causal", causalQ, rec.rawFinalSpan(), rec.projectedFinalSpan(),
                rec.defectCodes(), rec.dualGroundedInBodyAndVault()
        );
        assertTrue(arb.accepted());

        // 验证 Additive Itemized Total 分项时长单位补全
        String itemizedQ = "How many weeks in total did I spend on 'Alpha' and 'Beta'?";
        QuestionRequirementSpec itemSpec = specCompiler.compile(itemizedQ);
        AnswerSurfaceContract itemContract = fasapEngine.compileContract(itemizedQ, itemSpec, null);
        assertEquals(AnswerSurfaceContract.SurfaceFormatMode.ADDITIVE_ITEMIZED_TOTAL, itemContract.surfaceMode());
        assertTrue(itemContract.requiresItemizedSubWitnesses());

        FullEvidenceVault itemVault = new FullEvidenceVault();
        itemVault.recordCorpusPassages(List.of("Alpha took 3 weeks and Beta took 5 weeks."));
        BidirectionalProjectionReceipt itemRec = projector.auditAndProject(
                "req-item",
                itemContract,
                "Alpha is 3 weeks and Beta is 5 weeks, sum = 8.\nFinal Answer: 8",
                "3 weeks + 5 weeks = 8",
                itemVault
        );
        assertTrue(itemRec.repaired());
        assertEquals("8 weeks", itemRec.projectedFinalSpan());
    }

    @Test
    void specCompilerResolvesHowManyMoreAndSuppressesImplicitPercentWithoutPercentColumn() {
        QuestionRequirementSpecCompiler compiler = new QuestionRequirementSpecCompiler();
        String diffQ = "How many more games did Team Alpha win than Team Beta?";
        QuestionRequirementSpec diffSpec = compiler.compile(diffQ, false);
        assertEquals(QuestionRequirementSpec.MetricType.ABSOLUTE_DIFF, diffSpec.metricType());

        String rawCountTable = "{\"columns\":[\"Party\",\"Seats\"],\"data\":[[\"Red\",30],[\"Blue\",20]]}";
        String pctTable = "{\"columns\":[\"Party\",\"Share %\"],\"data\":[[\"Red\",60.0],[\"Blue\",40.0]]}";
        assertFalse(ExogenousPremiseAndBimodalContractEngine.hasExplicitPercentColumn(rawCountTable));
        assertTrue(ExogenousPremiseAndBimodalContractEngine.hasExplicitPercentColumn(pctTable));
        String ratioQ = "What is the ratio of Red seats to Blue seats?";
        QuestionRequirementSpec noPctSpec = compiler.compile(ratioQ, false);
        assertEquals("", noPctSpec.requiredUnit());
        assertFalse(noPctSpec.atomicChecklist().contains("CHECK_UNIT_PERCENTAGE"));
    }

    @Test
    void penetratesReasoningChainForLeftModifierAndCanonicalizesLegalDotsAndCommaDuplicates() {
        BidirectionalLosslessProjector projector = new BidirectionalLosslessProjector();
        FormalAnswerProjectionEngine fasapEngine = new FormalAnswerProjectionEngine();
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler();
        SafeMonotonicCompositionArbiter arbiter = new SafeMonotonicCompositionArbiter();

        // 1. 算子 A 思维链穿透：正文仅输出 Final Answer: Latin，修饰词仅在 rawReasoning 中出现
        String langQ = "What language did the scholar write in?";
        AnswerSurfaceContract entityContract = fasapEngine.compileContract(langQ, specCompiler.compile(langQ), null);
        FullEvidenceVault langVault = new FullEvidenceVault();
        langVault.recordCorpusPassages(List.of("Historical chronicle states the scholar wrote in Medieval Latin."));
        BidirectionalProjectionReceipt leftRec = projector.auditAndProject(
                "req-left-reason",
                entityContract,
                "Final Answer: Latin",
                "Checking source documents: the chronicle explicitly mentions Medieval Latin as the language.",
                langVault
        );
        assertTrue(leftRec.repaired());
        assertEquals("Medieval Latin", leftRec.projectedFinalSpan());
        assertTrue(arbiter.arbitrateSurfaceProjection(
                "req-left-reason", langQ, leftRec.rawFinalSpan(), leftRec.projectedFinalSpan(),
                leftRec.defectCodes(), leftRec.dualGroundedInBodyAndVault()
        ).accepted());

        // 2. 算子 D 规则 N4：法定缩写句点双证恢复
        String compQ = "Which parent corporation owns the workshop?";
        AnswerSurfaceContract compContract = fasapEngine.compileContract(compQ, specCompiler.compile(compQ), null);
        FullEvidenceVault compVault = new FullEvidenceVault();
        compVault.recordCorpusPassages(List.of("The workshop is a wholly owned subsidiary of Acme Inc."));
        BidirectionalProjectionReceipt dotRec = projector.auditAndProject(
                "req-legal-dot", compContract, "Final Answer: Acme Inc", "", compVault
        );
        assertTrue(dotRec.repaired());
        assertEquals("Acme Inc.", dotRec.projectedFinalSpan());

        // 3. 算子 D 规则 N5：逗号列表保序去重
        String listQ = "List the airlines mentioned chronologically.";
        AnswerSurfaceContract listContract = fasapEngine.compileContract(listQ, specCompiler.compile(listQ), null);
        FullEvidenceVault listVault = new FullEvidenceVault();
        listVault.recordCorpusPassages(List.of("Flights used Alpha Air, Beta Air, and Gamma Air, plus another trip on Alpha Air."));
        BidirectionalProjectionReceipt dedupRec = projector.auditAndProject(
                "req-comma-dedup",
                listContract,
                "Final Answer: Alpha Air, Beta Air, Gamma Air, Alpha Air",
                "",
                listVault
        );
        assertTrue(dedupRec.repaired());
        assertEquals("Alpha Air, Beta Air, Gamma Air", dedupRec.projectedFinalSpan());
    }
}

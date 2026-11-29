package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.CognitiveStepPhase;
import tech.qiantong.qknow.hermes.cognitive.control.DualSystemThinkingMode;
import tech.qiantong.qknow.hermes.cognitive.control.EpistemicDampingSignal;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemGate;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemReceipt;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemSignal;
import tech.qiantong.qknow.hermes.cognitive.control.StepComputePolicy;
import tech.qiantong.qknow.hermes.cognitive.control.StepManifoldDifficultySignal;
import tech.qiantong.qknow.hermes.cognitive.projection.AnswerProjectionAuditReceipt;
import tech.qiantong.qknow.hermes.cognitive.projection.AnswerSurfaceContract;
import tech.qiantong.qknow.hermes.cognitive.projection.FormalAnswerProjectionEngine;
import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraph;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraphCompiler;
import tech.qiantong.qknow.hermes.cognitive.verification.QuestionRequirementSpecCompiler;
import tech.qiantong.qknow.hermes.memory.bitemporal.causal.TemporalAnchorQueryParser;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 13.2 (FASAP) 形式化答案表层无损投影与终局单调保底门控契约单测。
 */
class Phase13_2FormalAnswerProjectionAndFinalGateContractTest {

    @Test
    void losslessProjectionStripsAddressNoiseRestoresFullEntitiesAndDetectsMissingStats() {
        FormalAnswerProjectionEngine engine = new FormalAnswerProjectionEngine();
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler(new TemporalAnchorQueryParser());
        EvidenceSlotGraphCompiler slotCompiler = new EvidenceSlotGraphCompiler();

        // 1. 多余地址后缀剥离（双证保真：Toronto Coach Terminal 真实存在于证据与正文）
        String hopQ = "Where do Greyhound buses leave from in the city where Nelvana is headquartered?";
        EvidenceSlotGraph hopGraph = slotCompiler.compile("req-loc", hopQ, specCompiler.compile(hopQ), null, false);
        AnswerSurfaceContract entityContract = engine.compileContract(hopQ, specCompiler.compile(hopQ), hopGraph);
        assertEquals(AnswerSurfaceContract.SurfaceFormatMode.CONCISE_ENTITY, entityContract.surfaceMode());
        assertTrue(entityContract.requireFinalThinkVerification());

        AnswerProjectionAuditReceipt addrAudit = engine.auditAndProject(
                "req-loc", entityContract,
                "Greyhound Canada operated from the Toronto Coach Terminal.\n\nFinal Answer: Toronto Coach Terminal at 610 Bay Street, Downtown Toronto",
                "Resolved bridge city Toronto and Toronto Coach Terminal.",
                "Greyhound Canada buses departed from Toronto Coach Terminal.",
                null, false
        );
        assertTrue(addrAudit.deterministicRepairApplied());
        assertEquals("Toronto Coach Terminal", addrAudit.projectedFinalSpan());
        assertTrue(addrAudit.repairedFullOutput().endsWith("Final Answer: Toronto Coach Terminal"));

        // 2. 专有组织名称 "of ..." 截断无损回指（Canadian-American Association -> Canadian-American Association of Professional Baseball）
        String orgQ = "Which baseball league did the team at Holman Stadium compete in?";
        AnswerSurfaceContract orgContract = engine.compileContract(orgQ, specCompiler.compile(orgQ), null);
        AnswerProjectionAuditReceipt orgAudit = engine.auditAndProject(
                "req-org", orgContract,
                "The Pittsfield Colonials competed in the independent Canadian-American Association of Professional Baseball.\n\nFinal Answer: Canadian-American Association",
                "",
                "Pittsfield Colonials joined the Canadian-American Association of Professional Baseball.",
                null, false
        );
        assertTrue(orgAudit.deterministicRepairApplied());
        assertEquals("Canadian-American Association of Professional Baseball", orgAudit.projectedFinalSpan());

        // 3. 表格实体全称无损回指（Kayin State -> Kayin State Hluttaw）
        String tableJson = """
                {
                  "columns": ["State/Region Hluttaw", "Elected MPs", "Military MPs", "Total MPs"],
                  "data": [["Kayin State Hluttaw", "17", "6", "23"]]
                }
                """;
        String tabQ = "Which state/region has the highest proportion of Military MPs to total MPs?";
        EvidenceSlotGraph tabGraph = slotCompiler.compile("req-tab", tabQ, specCompiler.compile(tabQ), tableJson, false);
        AnswerSurfaceContract tabContract = engine.compileContract(tabQ, specCompiler.compile(tabQ), tabGraph);
        AnswerProjectionAuditReceipt tabAudit = engine.auditAndProject(
                "req-tab", tabContract,
                "Kayin State Hluttaw has 26.09%.\n\nFinal Answer: Kayin State, 26.09%",
                "",
                "Row: Kayin State Hluttaw | 17 | 6 | 23",
                null, false
        );
        assertTrue(tabAudit.deterministicRepairApplied());
        assertEquals("Kayin State Hluttaw, 26.09%", tabAudit.projectedFinalSpan());

        // 4. 相关性题缺失强弱方向标签时确定性补全
        String corrQ = "What is the correlation between total fertility rate and natural growth?";
        AnswerSurfaceContract corrContract = engine.compileContract(corrQ, specCompiler.compile(corrQ), null);
        assertEquals(AnswerSurfaceContract.SurfaceFormatMode.CORRELATION_WITH_STAT, corrContract.surfaceMode());
        AnswerProjectionAuditReceipt corrAudit = engine.auditAndProject(
                "req-corr", corrContract,
                "Pearson correlation coefficient r = 0.4906.\n\nFinal Answer: 0.49",
                "",
                "Table rows numeric computed.",
                null, false
        );
        assertTrue(corrAudit.deterministicRepairApplied());
        assertTrue(corrAudit.projectedFinalSpan().toLowerCase().contains("positive correlation"));
        assertTrue(corrAudit.projectedFinalSpan().contains("0.49"));

        // 5. Phase 13b 防回归：禁止因前两词共享 ("school of") 将冠军错替为亚军全称
        String pepTableJson = """
                {
                  "columns": ["Team", "Average Skill Score"],
                  "data": [
                    ["School of Saint Anthony SSA Seagulls", "66.25"],
                    ["School of the Holy Spirit SHS Pep Squad", "64.50"]
                  ]
                }
                """;
        String pepQ = "Which team achieved the highest Average Skill Score?";
        EvidenceSlotGraph pepGraph = slotCompiler.compile("req-pep", pepQ, specCompiler.compile(pepQ), pepTableJson, false);
        AnswerSurfaceContract pepContract = engine.compileContract(pepQ, specCompiler.compile(pepQ), pepGraph);
        AnswerProjectionAuditReceipt pepAudit = engine.auditAndProject(
                "req-pep", pepContract,
                "School of Saint Anthony SSA Seagulls is 66.25; School of the Holy Spirit SHS Pep Squad is 64.50.\n\nFinal Answer: school of saint anthony ssa seagulls",
                "",
                "Row 1: School of Saint Anthony SSA Seagulls | 66.25\nRow 2: School of the Holy Spirit SHS Pep Squad | 64.50",
                null, false
        );
        assertFalse(pepAudit.deterministicRepairApplied(), "精确命中目标表格单元时严禁被共享前缀亚军误替换");
        assertEquals("school of saint anthony ssa seagulls", pepAudit.projectedFinalSpan());

        // 6. Phase 13b 防回归：支持逗号分隔门牌地址无损剥离 ("Toronto Coach Terminal, 610 Bay Street" -> "Toronto Coach Terminal")
        AnswerProjectionAuditReceipt commaAddrAudit = engine.auditAndProject(
                "req-loc-comma", entityContract,
                "Greyhound Canada operated from the Toronto Coach Terminal.\n\nFinal Answer: Toronto Coach Terminal, 610 Bay Street",
                "Resolved Toronto Coach Terminal.",
                "Greyhound Canada departed from Toronto Coach Terminal.",
                null, false
        );
        assertTrue(commaAddrAudit.deterministicRepairApplied());
        assertEquals("Toronto Coach Terminal", commaAddrAudit.projectedFinalSpan());
    }

    @Test
    void monotonicFinalizationGateEscalatesComplexNoneAndForbidsSystem2Downgrade() {
        MonotonicDualSystemGate gate = new MonotonicDualSystemGate();
        StepComputePolicy policy = new StepComputePolicy();
        policy.calibrateFromDefaultMultiHopPrior();

        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Which role did Bloomberg name Namibia?", 1024);
        StepManifoldDifficultySignal s1 = new StepManifoldDifficultySignal(
                CognitiveStepPhase.EXPLORE_RETRIEVE, List.of(), 0.02, 0.10, 2, 0,
                false, 0.35, DeepSeekReasoningEffort.NONE, false
        );
        MonotonicDualSystemSignal sig1 = new MonotonicDualSystemSignal(
                new EpistemicDampingSignal(s1, 0.75, 0, 0L, 6000L, true),
                0.15, false, 0, 2, true, 0.35
        );

        // 先走 S1 NONE
        MonotonicDualSystemReceipt r0 = gate.decideStep("req-fin-1", 0, qVec, sig1, List.of(), policy);
        assertEquals(DualSystemThinkingMode.SYSTEM1_FAST_NONE, r0.modeAfter());

        // 复杂多跳样本终局企图 NONE 直出 -> 必须唯一一次升档至 LOW (cap=768)
        FormalAnswerProjectionEngine projEngine = new FormalAnswerProjectionEngine();
        AnswerSurfaceContract complexContract = projEngine.compileContract(
                "What title did Bloomberg give to the African nation?", null,
                new EvidenceSlotGraph("req-fin-1", "q", 3, List.of(), List.of(), List.of(), false, false, 0L)
        );
        assertTrue(complexContract.requireFinalThinkVerification());

        MonotonicDualSystemReceipt finEsc = gate.decideFinalizationStep(
                "req-fin-1", 1, qVec, complexContract, sig1, policy
        );
        assertEquals(DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK, finEsc.modeAfter());
        assertEquals(DeepSeekReasoningEffort.LOW, finEsc.chosenEffort());
        assertEquals(MonotonicDualSystemGate.S2_FINALIZATION_COMPLETION_CAP, finEsc.recommendedMaxCompletionTokens());
        assertTrue(finEsc.irreversibleEscalationTriggered());
        assertEquals(1, gate.getEscalationCount("req-fin-1"));

        // 再次调用终局停机保底：严禁回退 NONE，全会话升档次数仍为 1
        MonotonicDualSystemReceipt finLocked = gate.decideFinalizationStep(
                "req-fin-1", 2, qVec, complexContract, sig1, policy
        );
        assertEquals(DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK, finLocked.modeAfter());
        assertEquals(DeepSeekReasoningEffort.LOW, finLocked.chosenEffort());
        assertFalse(finLocked.irreversibleEscalationTriggered());
        assertEquals(1, gate.getEscalationCount("req-fin-1"));
        assertEquals(1L, ((Number) gate.getTelemetryStats().get("totalFinalizationDowngradesPrevented")).longValue());
    }
}

package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.treesearch.MonotonicBranchAcceptanceArbiter;
import tech.qiantong.qknow.hermes.cognitive.treesearch.NeuroSymbolicBranchEvaluator;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotClosureEngine;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraph;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraphCompiler;
import tech.qiantong.qknow.hermes.cognitive.verification.QuestionRequirementSpec;
import tech.qiantong.qknow.hermes.cognitive.verification.QuestionRequirementSpecCompiler;
import tech.qiantong.qknow.hermes.cognitive.verification.SlotClosureAuditReceipt;
import tech.qiantong.qknow.hermes.memory.bitemporal.causal.TemporalAnchorQueryParser;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 12.3 (ESCF) Turn-0 证据槽位编译、四类客观缺陷拦截与竞争假设证伪契约单测。
 */
class Phase12_3EvidenceSlotClosureFalsificationContractTest {

    @Test
    void compilerAndEngineDetectTableEntityTruncationAndDenominatorAmbiguity() {
        EvidenceSlotGraphCompiler compiler = new EvidenceSlotGraphCompiler();
        EvidenceSlotClosureEngine engine = new EvidenceSlotClosureEngine();
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler(new TemporalAnchorQueryParser());

        String tableQ = "Which state/region has the highest proportion of Military MPs to total MPs, and what percentage is it?";
        QuestionRequirementSpec baseSpec = specCompiler.compile(tableQ);
        String tableJson = """
                {
                  "columns": ["State/Region Hluttaw", "Elected MPs", "Military MPs", "Total MPs"],
                  "data": [
                    ["Kayah State Hluttaw", "14", "6", "20"],
                    ["Kayin State Hluttaw", "17", "6", "23"],
                    ["Kayin State Hluttaw Assembly", "8", "6", "14"]
                  ]
                }
                """;

        EvidenceSlotGraph graph = compiler.compile("req-tab-1", tableQ, baseSpec, tableJson, false);
        assertTrue(graph.tableEntityValues().contains("Kayin State Hluttaw"));
        assertTrue(graph.hasAmbiguousTableDenominator(), "存在 Elected MPs 与 Total MPs 多分母列时必须标出竞争分母歧义");

        // 模拟初答擅自截断实体名且只用单一公式未对比竞争分母
        SlotClosureAuditReceipt receipt = engine.auditBeforeFinalization(
                graph,
                "The highest share is 26.09%.\n\nFinal Answer: Kayin State, 26.09%",
                "6 / 23 = 26.09%",
                "Kayin State Hluttaw row has Military=6, Total=23",
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                "ans = 6 / 23 * 100"
        );
        assertTrue(receipt.objectiveDefectDetected());
        assertTrue(receipt.defectCodes().contains("ESCF_TABLE_ENTITY_TRUNCATED"),
                "必须精确检出表内实体 Kayin State Hluttaw 被截断为 Kayin State");
        assertTrue(receipt.defectCodes().contains("ESCF_TABLE_DENOMINATOR_AMBIGUITY"),
                "必须精确检出未核对竞争分母列定义");
        assertTrue(receipt.shouldTriggerBoundedFalsification());
    }

    @Test
    void detectsCompetingMultiHopBranchUnderTightBhattacharyyaMarginAndMissingWitnesses() {
        EvidenceSlotGraphCompiler compiler = new EvidenceSlotGraphCompiler();
        EvidenceSlotClosureEngine engine = new EvidenceSlotClosureEngine();
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler(new TemporalAnchorQueryParser());

        String fourHopQ = "Which television network broadcasts the version of the show that was created in the country where General Santos Bay's home nation has an embassy?";
        EvidenceSlotGraph hopGraph = compiler.compile("req-4hop", fourHopQ, specCompiler.compile(fourHopQ), null, false);
        assertTrue(hopGraph.estimatedHopCount() >= 3);

        // 构造竞争余弦边际 Delta_cos < delta*（两篇候选与问题高度接近）
        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(fourHopQ, 1024);
        float[] cand1 = qVec.clone();
        float[] cand2 = qVec.clone();
        SlotClosureAuditReceipt hopAudit = engine.auditBeforeFinalization(
                hopGraph,
                "Brunei's version aired on RTB.\n\nFinal Answer: Radio Television Brunei",
                "Sarangani Bay is near General Santos; Brunei has an embassy.",
                "The Biggest Loser Brunei aired on Radio Television Brunei.",
                List.of("Sarangani Bay", "Brunei", "The Biggest Loser", "The Biggest Loser (American TV series)"),
                List.of("Sarangani Bay", "Brunei"),
                List.of(cand1, cand2),
                qVec,
                null,
                null
        );
        assertTrue(hopAudit.bhattacharyyaTriggerActive(), "零余弦边际必须激活定理 3 Bhattacharyya 竞争证伪触发器");
        assertTrue(hopAudit.defectCodes().contains("ESCF_COMPETING_HYPOTHESIS_UNFALSIFIED"),
                "存在未读竞争分支且缺少 'created' 修饰词锚定时必须拦截早跳锁死");

        // 多会话计数题仅输出孤立数字，必须触发 ESCF_ENUMERATION_WITNESS_OMITTED
        String enumQ = "How many weddings have I attended in 2023? (Current Reference Date: 2023/11/01)";
        EvidenceSlotGraph enumGraph = compiler.compile("req-enum", enumQ, specCompiler.compile(enumQ), null, true);
        assertTrue(enumGraph.requiresEnumerationWithCount());

        SlotClosureAuditReceipt enumAudit = engine.auditBeforeFinalization(
                enumGraph,
                "(1) Rachel and Mike; (2) Emily and Sarah; (3) Jen and Tom.\n\nFinal Answer: 3",
                "Listed three weddings: (1) Rachel and Mike; (2) Emily and Sarah; (3) Jen and Tom.",
                "Wedding sessions verified",
                List.of("sess_1", "sess_2", "sess_3"),
                List.of("sess_1", "sess_2", "sess_3"),
                List.of(),
                null,
                null,
                null
        );
        assertTrue(enumAudit.defectCodes().contains("ESCF_ENUMERATION_WITNESS_OMITTED"));
    }

    @Test
    void arbiterAcceptsSlotDefectRepairWhileLockingCleanPrimaryAgainstSycophancy() {
        MonotonicBranchAcceptanceArbiter arbiter = new MonotonicBranchAcceptanceArbiter();
        var primaryHighConf = new NeuroSymbolicBranchEvaluator.BranchEvaluationOutcome(
                0.88, 0.90, 0.94, 0.05, 0.02, false, null, ""
        );
        var cleanCandidate = new NeuroSymbolicBranchEvaluator.BranchEvaluationOutcome(
                0.86, 0.90, 0.92, 0.15, 0.02, false, null, ""
        );

        // 1. 若无 ESCF 客观缺陷且未超越 +0.08 裕度，即使有新见证也严格保持反谄媚锁定
        var legacyLocked = arbiter.arbitrate(
                "req-clean", primaryHighConf, false, false,
                cleanCandidate, false, 1, true,
                MonotonicBranchAcceptanceArbiter.DEFAULT_ACCEPTANCE_MARGIN_DELTA
        );
        assertFalse(legacyLocked.candidateAccepted());
        assertEquals("REJECTED_INSUFFICIENT_VALUE_MARGIN", legacyLocked.decisionRationale());

        // 2. 若 ESCF 检出客观缺陷且候选分支消除了全部缺陷，即使得分未赢 0.08 也合法解锁纠偏采纳
        var slotRepaired = arbiter.arbitrateWithSlotClosure(
                "req-escf-repair", primaryHighConf, false, false, true,
                cleanCandidate, false, false, 1, true,
                MonotonicBranchAcceptanceArbiter.DEFAULT_ACCEPTANCE_MARGIN_DELTA
        );
        assertTrue(slotRepaired.candidateAccepted());
        assertEquals("REPAIRED_PRIMARY_OBJECTIVE_DEFECT", slotRepaired.decisionRationale());
    }

    @Test
    void tightenedEscfPreventsFalseTriggersWhilePreservingShareChangeDetection() {
        EvidenceSlotGraphCompiler compiler = new EvidenceSlotGraphCompiler();
        EvidenceSlotClosureEngine engine = new EvidenceSlotClosureEngine();
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler(new TemporalAnchorQueryParser());

        // 1. 普通年份列表格（如 2008/2009/2010）不应误判为存在竞争分母歧义
        String yearQ = "Which airport had the largest difference between 2008 and 2010?";
        String yearTableJson = """
                {
                  "columns": ["Airport", "2008", "2009", "2010"],
                  "data": [["George Enescu International Airport", "12000", "15000", "21000"]]
                }
                """;
        EvidenceSlotGraph yearGraph = compiler.compile("req-year", yearQ, specCompiler.compile(yearQ), yearTableJson, false);
        assertFalse(yearGraph.hasAmbiguousTableDenominator(), "普通年份差值表不应误报分母口径歧义");

        // 2. Duma 席位份额变化题（仅单列含 seats/duma）必须检出 share vs raw 口径歧义
        String dumaQ = "What is the share change of Kadets in the State Duma?";
        String dumaTableJson = """
                {
                  "columns": ["Party", "First Duma Seats", "Second Duma Seats"],
                  "data": [["Kadets", "179", "98"]]
                }
                """;
        EvidenceSlotGraph dumaGraph = compiler.compile("req-duma", dumaQ, specCompiler.compile(dumaQ), dumaTableJson, false);
        assertTrue(dumaGraph.hasAmbiguousTableDenominator(), "Duma 席位份额变化题必须触发 share-vs-raw 口径审验");

        // 3. 3-hop/4-hop 在已读足 >= estimatedHopCount 篇候选时不得误报竞争假说未证伪
        String threeHopQ = "Which terminal serves the city where the studio that produced A Cosmic Christmas is headquartered?";
        EvidenceSlotGraph threeHopGraph = compiler.compile("req-3hop-ok", threeHopQ, specCompiler.compile(threeHopQ), null, false);
        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(threeHopQ, 1024);
        SlotClosureAuditReceipt enoughReadAudit = engine.auditBeforeFinalization(
                threeHopGraph,
                "Final Answer: Toronto Coach Terminal",
                "Produced by Nelvana in Toronto; Greyhound used Toronto Coach Terminal.",
                "Nelvana headquartered in Toronto; Greyhound Canada operated from Toronto Coach Terminal.",
                List.of("A Cosmic Christmas", "Nelvana", "Toronto", "Greyhound Canada"),
                List.of("A Cosmic Christmas", "Nelvana", "Toronto", "Greyhound Canada"),
                List.of(qVec.clone(), qVec.clone()),
                qVec,
                null,
                null
        );
        assertFalse(enoughReadAudit.defectCodes().contains("ESCF_COMPETING_HYPOTHESIS_UNFALSIFIED"),
                "已读篇数 >= estimatedHopCount 时不得再因未读干扰文档误触 BCBT");

        // 4. 普通数字计数题（bikes/devices）不误触发 ESCF_ENUMERATION_WITNESS_OMITTED
        String bikeQ = "How many bikes do I own? (Current Reference Date: 2023/05/21)";
        EvidenceSlotGraph bikeGraph = compiler.compile("req-bike", bikeQ, specCompiler.compile(bikeQ), null, true);
        SlotClosureAuditReceipt bikeAudit = engine.auditBeforeFinalization(
                bikeGraph,
                "Final Answer: three",
                "Verified bike count across sessions: (1) road bike, (2) mountain bike, (3) commuter bike.",
                "I've got three bikes.",
                List.of("sess_bike"),
                List.of("sess_bike"),
                List.of(),
                null,
                null,
                null
        );
        assertFalse(bikeAudit.defectCodes().contains("ESCF_ENUMERATION_WITNESS_OMITTED"),
                "非 weddings/couples/airlines 等列表主题的纯数字计数题不得误触枚举见证拦截");
    }
}

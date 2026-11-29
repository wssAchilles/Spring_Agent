package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.cognitive.adjudication.QuasiIdentifierClosureIsolator;
import tech.qiantong.qknow.hermes.cognitive.treesearch.MonotonicBranchAcceptanceArbiter;
import tech.qiantong.qknow.hermes.cognitive.treesearch.NeuroSymbolicBranchEvaluator;
import tech.qiantong.qknow.hermes.cognitive.verification.DirectedHopClosureGovernor;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraph;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraphCompiler;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 18.1 (H-NSCDS v13, DHV-CG) 有向子问句 DAG 逐跳闭环、48 槽优先级闭包、零先验恢复与仲裁硬拒绝单测。
 */
class Phase18_1DirectedHopClosureAntiDeadlockContractTest {

    @Test
    void compilesDirectedHopDagAndBlocksPrematureStopWithoutFullTextReads() {
        DirectedHopClosureGovernor governor = new DirectedHopClosureGovernor();
        EvidenceSlotGraphCompiler slotCompiler = new EvidenceSlotGraphCompiler();

        String q = "What is the birth place of the official with whose election the movement of the 1920s began?";
        EvidenceSlotGraph baseGraph = slotCompiler.compile("req-dhv-1", q, null, null, false);
        var dag = governor.compileDirectedHopDag("req-dhv-1", q, baseGraph);

        assertTrue(dag.hops().size() >= 2 && dag.hops().size() <= 4);
        assertEquals(2, dag.requiredMinFullReads());
        // 严格前向无环验证：依赖边父节点顺序必小于当前节点
        for (var h : dag.hops()) {
            for (String dep : h.dependsOnHopIds()) {
                int depOrder = Integer.parseInt(dep.replace("hop_", ""));
                assertTrue(depOrder < h.hopOrder());
            }
        }

        // 仅读 0 或 1 篇全文且存在未读候选时，即便 Turn-0 有摘要，也必须拦截早停
        var gate0 = governor.evaluateStopGate(
                dag, 1, 6, 1,
                List.of("Election_1924", "Town_Alpha"),
                Set.of(),
                false, false
        );
        assertTrue(gate0.prematureStopBlocked());
        assertEquals(0, gate0.verifiedHops());
        assertFalse(gate0.unverifiedHopDirectives().isEmpty());

        // 分别全文精读两跳独立文档后，DAG 全部闭环放行
        Map<String, String> contentMap = Map.of(
                "Election_1924", "In the 1924 election, Marcus Vance led the movement of the 1920s.",
                "Town_Alpha", "Marcus Vance was born in Silver Springs, his exact birth place."
        );
        var updatedDag = governor.updateHopVerifications(dag, Set.of("Election_1924", "Town_Alpha"), contentMap, "");
        var gateDone = governor.evaluateStopGate(
                updatedDag, 2, 6, 2,
                List.of("Election_1924", "Town_Alpha"),
                Set.of("Election_1924", "Town_Alpha"),
                false, false
        );
        assertEquals(dag.hops().size(), gateDone.verifiedHops());
        assertEquals(1.0, gateDone.hopClosureRatio(), 1e-9);
        assertFalse(gateDone.prematureStopBlocked());
    }

    @Test
    void expandsQicClosureTo48PrioritySlotsAndPurgesTaintedPriorPlaintextOnFallback() {
        QuasiIdentifierClosureIsolator isolator = new QuasiIdentifierClosureIsolator();
        DirectedHopClosureGovernor governor = new DirectedHopClosureGovernor();

        // 构造超过 24 个实体的噪声语料 + 目标段落含二跳专名
        List<String> noisyCorpus = new java.util.ArrayList<>();
        String[] roman = {"One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten",
                "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen"};
        for (int i = 0; i < roman.length; i++) {
            String tag = roman[i];
            noisyCorpus.add("NoiseDoc " + tag + "\nAlphaCity " + tag + " hosted BetaLeague " + tag + " and GammaAward " + tag + ".");
        }
        String targetPriority = "TargetBridgeDoc\nMarcus Vance was born in Silver Springs Valley.";
        noisyCorpus.add(targetPriority);

        var session = isolator.createClosureSessionWithPriority(
                "req-qic-48",
                "Where was the leader born?",
                List.of(targetPriority),
                noisyCorpus,
                "WrongPriorTown",
                false,
                48
        );
        assertTrue(session.tokenToSymbol().size() > 24, "优先级闭包配额必须突破旧版 24 槽限制");
        assertTrue(session.tokenToSymbol().containsKey("Silver Springs Valley"),
                "优先级段落中的二跳目标实体必须进入符号映射");

        List<String> ortho = governor.buildOrthogonalPriorPurgePassages(
                List.of(targetPriority),
                noisyCorpus,
                Set.of("NoiseDoc One", "NoiseDoc Two"),
                4
        );
        assertTrue(ortho.get(0).contains("Silver Springs Valley"));
        assertFalse(ortho.stream().anyMatch(p -> p.startsWith("NoiseDoc One\n")));

        String recoveryPrompt = governor.buildZeroPriorEchoRecoveryPrompt(
                "Where was Marcus Vance born?", ortho, List.of("TargetBridgeDoc"), "Read hop_2"
        );
        assertFalse(recoveryPrompt.contains("WrongPriorTown"),
                "零先验正交恢复 Prompt 中绝对禁止出现错误先验实体明文");
        assertTrue(DirectedHopClosureGovernor.isBareMonthAnswer("Final Answer: July"));
        assertFalse(DirectedHopClosureGovernor.isBareMonthAnswer("Final Answer: July 11, 2017"));
    }

    @Test
    void arbiterStrictlyRejectsCandidateWithZeroHitPriorOrBareMonthHardDefect() {
        MonotonicBranchAcceptanceArbiter arbiter = new MonotonicBranchAcceptanceArbiter();
        var cfg = HnscdsAblationConfig.g50HnscdsV13Ultimate(42L);
        var evaluator = new NeuroSymbolicBranchEvaluator(null, null);

        var primaryEval = evaluator.evaluate(new NeuroSymbolicBranchEvaluator.BranchEvaluationInput(
                "p", "When was the game?", "thinking", "Final Answer: July",
                "evidence", null, List.of(), new float[1024], new float[1024],
                null, 500, 8192, false, cfg
        ));
        var badCandEval = evaluator.evaluate(new NeuroSymbolicBranchEvaluator.BranchEvaluationInput(
                "c", "When was the game?", "longer reasoning", "Final Answer: July",
                "evidence", null, List.of(), new float[1024], new float[1024],
                null, 600, 8192, false, cfg
        ));

        var rejectedReceipt = arbiter.arbitrateWithDirectedClosure(
                "req-arb-dhv", primaryEval, false, false, true, true,
                badCandEval, false, false, true, 1, false, 0.08
        );
        assertFalse(rejectedReceipt.candidateAccepted(),
                "候选分支仍含 0 命中先验或裸月份硬缺陷时仲裁器必须 100% 拒绝");
        assertEquals("CANDIDATE_HAS_OBJECTIVE_HARD_DEFECT", rejectedReceipt.decisionRationale());
    }
}

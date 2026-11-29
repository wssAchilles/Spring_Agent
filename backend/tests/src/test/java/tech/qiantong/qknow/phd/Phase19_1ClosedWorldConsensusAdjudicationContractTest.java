package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.cognitive.adjudication.ClosedWorldEntityAdjudicator;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.treesearch.MonotonicBranchAcceptanceArbiter;
import tech.qiantong.qknow.hermes.cognitive.treesearch.NeuroSymbolicBranchEvaluator;
import tech.qiantong.qknow.hermes.cognitive.verification.DirectedHopClosureGovernor;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraph;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraphCompiler;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 19.1 (H-NSCDS v14, CW-CDCA) 闭世界候选集约束判别与双锚点跨文档共识门控契约单测。
 */
class Phase19_1ClosedWorldConsensusAdjudicationContractTest {

    @Test
    void extractsClosedWorldCandidatesPurgesPriorAndBreaksDeadlockMonotonically() {
        ClosedWorldEntityAdjudicator cw = new ClosedWorldEntityAdjudicator();
        MonotonicBranchAcceptanceArbiter arbiter = new MonotonicBranchAcceptanceArbiter();
        SafeMonotonicCompositionArbiter smca = new SafeMonotonicCompositionArbiter();
        var evaluator = new NeuroSymbolicBranchEvaluator(null, null);
        var cfg = HnscdsAblationConfig.g54HnscdsV14Ultimate(42L);

        String q = "What is the birth place of the US president with whose election the republican ascendancy of the 1920's began?";
        String p1 = "1924 United States presidential election\nIncumbent President Calvin Coolidge, the Republican candidate, was elected to a full term.";
        String p2 = "Plymouth Notch Cemetery\nThe Plymouth Notch Cemetery in Plymouth Notch, Vermont, is noted as the burial place for 30th President Calvin Coolidge.";
        String noise = "2019 Mississippi gubernatorial election\nRepublican Governor Phil Bryant is term limited.";
        List<String> corpus = List.of(noise, p1, p2);

        var candidates = cw.extractClosedWorldCandidates(
                q, List.of(p2, p1), corpus, "Blooming Grove, Ohio", 12
        );
        assertFalse(candidates.isEmpty());
        assertTrue(candidates.size() <= 12);
        assertTrue(candidates.stream().anyMatch(c -> c.verbatimEntity().contains("Plymouth Notch")),
                "闭世界候选集必须捕获语料支撑目标实体 Plymouth Notch");
        assertTrue(candidates.stream().noneMatch(c -> c.verbatimEntity().equalsIgnoreCase("Blooming Grove, Ohio")),
                "0 命中错误先验绝不允许进入闭世界候选集");

        String cwPrompt = cw.buildPrefixInvariantClosedWorldPrompt(q, candidates);
        assertFalse(cwPrompt.contains("Blooming Grove"), "闭世界提示词绝不可回显错误先验明文");

        var matchedCandidate = candidates.stream()
                .filter(c -> c.verbatimEntity().contains("Plymouth Notch"))
                .findFirst().orElseThrow();
        var cwReceipt = cw.verifyClosedWorldSelection(
                "req-cw-1",
                "Selected [" + matchedCandidate.code() + "].\nFinal Answer: " + matchedCandidate.verbatimEntity(),
                candidates,
                corpus
        );
        assertTrue(cwReceipt.resolvedWithinClosedWorld());
        assertTrue(cwReceipt.corpusHitCount() >= 1);
        assertTrue(cwReceipt.defectCodes().contains("CWESA_CLOSED_WORLD_ENTITY_PROJECTED"));
        assertTrue(smca.arbitrateSurfaceProjection(
                "req-cw-smca", q, "Blooming Grove, Ohio", cwReceipt.selectedVerbatimEntity(),
                cwReceipt.defectCodes(), true
        ).accepted());

        // 验证单调仲裁器放行由双 0 命中转向 hits>=1 闭世界候选的分支
        var primaryEval = evaluator.evaluate(new NeuroSymbolicBranchEvaluator.BranchEvaluationInput(
                "p", q, "prior guess", "Final Answer: Blooming Grove, Ohio",
                "", null, List.of(), new float[1024], new float[1024],
                null, 500, 8192, false, cfg
        ));
        var cwEval = evaluator.evaluate(new NeuroSymbolicBranchEvaluator.BranchEvaluationInput(
                "c", q, "closed world grounded", cwReceipt.repairedFullOutput(),
                p2, null, List.of(), new float[1024], new float[1024],
                null, 650, 8192, false, cfg
        ));
        var arbReceipt = arbiter.arbitrateWithDirectedClosure(
                "req-cw-arb", primaryEval, false, false, false, true,
                cwEval, false, false, false, 1, false, 0.05
        );
        assertTrue(arbReceipt.candidateAccepted());
        assertEquals("REPAIRED_PRIMARY_OBJECTIVE_DEFECT", arbReceipt.decisionRationale());
    }

    @Test
    void expandsClauselessMultiAnchorAndCategoryBridgeQuestionsToDualHopConsensusDag() {
        DirectedHopClosureGovernor governor = new DirectedHopClosureGovernor();
        EvidenceSlotGraphCompiler slotCompiler = new EvidenceSlotGraphCompiler();

        // 无从句双专名锚点问句（Bellagio + MGM Resorts international），旧版误降为 1/1 并被 "US city"<8 丢弃
        String qGeo = "The Bellagio resort owned by MGM Resorts international is located in which US city?";
        EvidenceSlotGraph gGeo = slotCompiler.compile("req-s1", qGeo, null, null, false);
        var dagGeo = governor.compileDirectedHopDagWithConsensus(
                "req-s1", qGeo, gGeo, List.of("Bellagio (resort)", "MGM Resorts International", "Las Vegas")
        );
        assertTrue(dagGeo.hops().size() >= 2, "双专名问句与短目标槽位应展开至少 2 跳");
        assertEquals(2, dagGeo.requiredMinFullReads());

        // 仅读 1 篇时应阻断早停
        var stopBlocked = governor.evaluateStopGate(
                dagGeo, 1, 6, 1,
                List.of("Bellagio (resort)", "MGM Resorts International"),
                Set.of("Bellagio (resort)"),
                false, false
        );
        assertTrue(stopBlocked.prematureStopBlocked(), "多文档双锚点仅读 1 篇且留有未读候选时必须拦截早停");

        // 无从句范畴桥接问句
        String qCat = "The Companions were the first of what type of cavalry?";
        EvidenceSlotGraph gCat = slotCompiler.compile("req-s2", qCat, null, null, false);
        var dagCat = governor.compileDirectedHopDagWithConsensus(
                "req-s2", qCat, gCat, List.of("Companion cavalry", "Shock troops")
        );
        assertTrue(dagCat.hops().size() >= 2, "first of what type 范畴桥接问句应展开为 2 跳共识 DAG");
        assertEquals(2, dagCat.requiredMinFullReads());
    }

    @Test
    void preservesStrictForwardAcyclicityUnderConsensusExpansion() {
        DirectedHopClosureGovernor governor = new DirectedHopClosureGovernor();
        String q = "In which US state is the university founded by John Harvard located?";
        var dag = governor.compileDirectedHopDagWithConsensus(
                "req-acyclic", q, null, List.of("Harvard University", "Massachusetts")
        );
        for (var h : dag.hops()) {
            for (String dep : h.dependsOnHopIds()) {
                int depOrder = Integer.parseInt(dep.replace("hop_", ""));
                assertTrue(depOrder < h.hopOrder(), "所有依赖边必须满足严格拓扑前向无环");
            }
        }
    }
}

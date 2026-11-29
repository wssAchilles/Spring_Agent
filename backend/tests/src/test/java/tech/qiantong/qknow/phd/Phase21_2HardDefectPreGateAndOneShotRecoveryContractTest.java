package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.adjudication.ClosedWorldEntityAdjudicator;
import tech.qiantong.qknow.hermes.cognitive.adjudication.OneShotClosedWorldRecoveryCoordinator;
import tech.qiantong.qknow.hermes.cognitive.adjudication.OneShotClosedWorldRecoveryCoordinator.OneShotClosedWorldRecoveryReceipt;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;
import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;
import tech.qiantong.qknow.hermes.cognitive.treesearch.HardDefectGatedRefinementPolicy;
import tech.qiantong.qknow.hermes.cognitive.treesearch.HardDefectGatedRefinementPolicy.PreRefinementDefectSignal;
import tech.qiantong.qknow.hermes.cognitive.treesearch.HardDefectGatedRefinementPolicy.PreRefinementGateReceipt;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 21.2 (LV-NSE 定理 21.2)：硬缺陷零废跑前置门控与一步闭世界融合恢复契约单测。
 */
class Phase21_2HardDefectPreGateAndOneShotRecoveryContractTest {

    @Test
    void blocksSycophanticCosineDriftRefinementAndRoutesObjectiveHardDefectsAccurately() {
        HardDefectGatedRefinementPolicy policy = new HardDefectGatedRefinementPolicy();

        // 1. 已读证据 (toolCallCount >= 1) 且无任何客观硬缺陷时，高向量余弦漂移必须被 100% 拦截，彻底杜绝 sycophancy 废跑
        PreRefinementGateReceipt blocked = policy.evaluatePreRefinementGate(new PreRefinementDefectSignal(
                "req-block", 2, 4,
                false, false, false, false, false, false, false, false, false,
                0.86, 0.91
        ));
        assertFalse(blocked.refinementAllowed());
        assertFalse(blocked.hasObjectiveHardDefect());
        assertTrue(blocked.blockedSycophanticCosineDrift());
        assertEquals(PreRefinementGateReceipt.RecoveryRoute.NONE, blocked.recommendedRoute());
        assertEquals("HDG_BLOCKED_SYCOPHANTIC_COSINE_DRIFT", blocked.reasonCode());

        // 2. 先验劫持触发时，直接精确路由至 ONE_SHOT_CLOSED_WORLD + MEDIUM/1280（废除三级串行 HIGH 套娃）
        PreRefinementGateReceipt priorHijack = policy.evaluatePreRefinementGate(new PreRefinementDefectSignal(
                "req-hijack", 3, 4,
                false, false, false, false, true, false, false, false, false,
                0.80, 0.25
        ));
        assertTrue(priorHijack.refinementAllowed());
        assertTrue(priorHijack.hasObjectiveHardDefect());
        assertEquals(PreRefinementGateReceipt.RecoveryRoute.ONE_SHOT_CLOSED_WORLD, priorHijack.recommendedRoute());
        assertEquals(DeepSeekReasoningEffort.MEDIUM, priorHijack.repairEffort());
        assertEquals(1280, priorHijack.repairMaxCompletionTokens());

        // 3. 硬失败或缺失 CodeAct 路由至高保真 SINGLE_STEP_REPAIR + HIGH/2048
        PreRefinementGateReceipt codeActMissing = policy.evaluatePreRefinementGate(new PreRefinementDefectSignal(
                "req-codeact", 2, 3,
                false, false, false, true, false, false, false, false, false,
                0.78, 0.15
        ));
        assertTrue(codeActMissing.refinementAllowed());
        assertEquals(PreRefinementGateReceipt.RecoveryRoute.SINGLE_STEP_REPAIR, codeActMissing.recommendedRoute());
        assertEquals(DeepSeekReasoningEffort.HIGH, codeActMissing.repairEffort());
        assertEquals(2048, codeActMissing.repairMaxCompletionTokens());

        // 4. 仅裸月精度/单位/过早停机等缺陷路由至单步 MEDIUM/1280 修复
        PreRefinementGateReceipt bareMonth = policy.evaluatePreRefinementGate(new PreRefinementDefectSignal(
                "req-month", 2, 3,
                false, false, false, false, false, true, false, false, false,
                0.85, 0.10
        ));
        assertTrue(bareMonth.refinementAllowed());
        assertEquals(PreRefinementGateReceipt.RecoveryRoute.SINGLE_STEP_REPAIR, bareMonth.recommendedRoute());
        assertEquals(DeepSeekReasoningEffort.MEDIUM, bareMonth.repairEffort());
        assertEquals(1280, bareMonth.repairMaxCompletionTokens());

        // 5. 高工具轮次(>6)合理性疑义拒答不得强行激发精炼废跑；而 0 工具且严重余弦漂移(>=0.85)保留单步核查
        PreRefinementGateReceipt deepAbstain = policy.evaluatePreRefinementGate(new PreRefinementDefectSignal(
                "req-abstain-ok", 7, 6,
                false, false, false, false, false, false, false, true, false,
                0.75, 0.30
        ));
        assertFalse(deepAbstain.refinementAllowed());

        PreRefinementGateReceipt zeroToolSevere = policy.evaluatePreRefinementGate(new PreRefinementDefectSignal(
                "req-zero-severe", 0, 0,
                false, false, false, false, false, false, false, false, false,
                0.75, 0.88
        ));
        assertTrue(zeroToolSevere.refinementAllowed());
        assertEquals(PreRefinementGateReceipt.RecoveryRoute.SINGLE_STEP_REPAIR, zeroToolSevere.recommendedRoute());

        assertEquals(6L, policy.getTelemetryStats().get("totalEvaluations"));
        assertEquals(1L, policy.getTelemetryStats().get("totalBlockedSycophanticDrift"));
        assertEquals(1L, policy.getTelemetryStats().get("totalOneShotClosedWorldRoutes"));
    }

    @Test
    void oneShotClosedWorldRecoveryResolvesInSinglePrefixInvariantLlmCall() {
        OneShotClosedWorldRecoveryCoordinator coordinator = new OneShotClosedWorldRecoveryCoordinator();
        List<String> priorityPassages = List.of(
                "[Tainted Prior Doc] Rumor says some other city like Brussels.",
                "[Clean Archive] The Winter Palace Convention was signed on December 24, 1814 in Saint Petersburg, Russian Empire."
        );
        List<String> allCorpus = List.of(
                "[Tainted Prior Doc] Rumor says some other city like Brussels.",
                "[Clean Archive] The Winter Palace Convention was signed on December 24, 1814 in Saint Petersburg, Russian Empire.",
                "[Distractor] Antwerp Harbor hosted a minor trade fair in 1816."
        );

        AtomicInteger llmCalls = new AtomicInteger(0);
        OneShotClosedWorldRecoveryReceipt receipt = coordinator.executeOneShotRecovery(
                "req-oneshot-1",
                "In which city was the Winter Palace Convention signed?",
                priorityPassages,
                allCorpus,
                Set.of("Tainted Prior Doc"),
                "Brussels",
                "ZONE0_IMMUTABLE_SYSTEM_PREFIX",
                prompt -> {
                    llmCalls.incrementAndGet();
                    assertTrue(prompt.contains("Saint Petersburg"), "闭世界提示词必须注入洁净候选实体");
                    return "Candidate matched in clean evidence.\nFinal Answer: Saint Petersburg";
                }
        );

        assertEquals(1, llmCalls.get(), "一步闭世界恢复严格只允许 1 次受限 LLM 调用");
        assertEquals(1, receipt.llmCallsUsed());
        assertTrue(receipt.zone0PrefixPreserved());
        assertTrue(receipt.candidateCount() >= 1);
        assertTrue(receipt.resolvedInClosedWorld());
        assertTrue(receipt.selectedVerbatimEntity().toLowerCase().contains("saint petersburg"));
        assertFalse(receipt.repairedFullOutput().isBlank());
        assertEquals("ONE_SHOT_CW_RESOLVED", receipt.reasonCode());
    }

    @Test
    void closedWorldAdjudicatorCapsEmbeddingCallsAndRecallsAcronymsAndMergedPriority() {
        AtomicInteger embedCalls = new AtomicInteger(0);
        EmbeddingModel countingMock = new EmbeddingModel() {
            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                throw new UnsupportedOperationException("Not used");
            }

            @Override
            public float[] embed(Document document) {
                return embed(document.getText());
            }

            @Override
            public float[] embed(String text) {
                embedCalls.incrementAndGet();
                return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(text, 1024);
            }
        };
        UnitSphereEmbeddingResolver resolver = new UnitSphereEmbeddingResolver(countingMock, 1000L);
        ClosedWorldEntityAdjudicator adjudicator = new ClosedWorldEntityAdjudicator(resolver);

        // 构造包含 90+ 不同专有名词及核心大写缩写 "NBC" 的大语料，验证两阶段筛选将嵌入调用封顶在 <= 25
        List<String> largeCorpus = new ArrayList<>();
        StringBuilder manyEntities = new StringBuilder("[Broadcasting Doc] The original network is NBC and it aired widely. ");
        for (int i = 0; i < 45; i++) {
            manyEntities.append("ArchiveEntity").append(i).append(" Foundation").append(i)
                    .append(" operated in District").append(i).append(", Sector").append(i).append(". ");
        }
        largeCorpus.add(manyEntities.toString());
        largeCorpus.add("[Secondary Doc] Later coverage referenced NBC alongside Northern Station Alpha and Western Bureau Beta.");

        List<ClosedWorldEntityAdjudicator.ClosedWorldCandidate> cands = adjudicator.extractClosedWorldCandidates(
                "Which broadcasting network originally aired the program in question?",
                List.of(largeCorpus.get(0)),
                largeCorpus,
                "Radio Television Brunei",
                16
        );
        assertFalse(cands.isEmpty());
        assertTrue(embedCalls.get() <= ClosedWorldEntityAdjudicator.DEFAULT_EMBED_RERANK_CANDIDATES + 1,
                "两阶段筛选后外部嵌入调用次数必须严格封顶于 <= 25，实测=" + embedCalls.get());
        assertTrue(cands.stream().anyMatch(c -> "NBC".equals(c.verbatimEntity())),
                "全大写实体缩写 NBC 必须被抽取进闭世界候选集");

        // 验证即使 priorityPassages 全部被标为 taintedReadTitles，融合优先池依然支持 1 步闭世界成功解析
        OneShotClosedWorldRecoveryCoordinator coordinator = new OneShotClosedWorldRecoveryCoordinator(
                new tech.qiantong.qknow.hermes.cognitive.verification.DirectedHopClosureGovernor(),
                adjudicator
        );
        OneShotClosedWorldRecoveryReceipt rec = coordinator.executeOneShotRecovery(
                "req-merged-cw",
                "Which broadcasting network originally aired the program?",
                List.of("[Broadcasting Doc] The original network is NBC and it aired widely."),
                largeCorpus,
                Set.of("Broadcasting Doc"),
                "Radio Television Brunei",
                "ZONE0_PREFIX",
                prompt -> "Final Answer: NBC"
        );
        assertEquals(1, rec.llmCallsUsed());
        assertTrue(rec.resolvedInClosedWorld());
        assertEquals("NBC", rec.selectedVerbatimEntity());
    }
}

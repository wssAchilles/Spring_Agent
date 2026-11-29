package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotClosureEngine;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraph;
import tech.qiantong.qknow.hermes.cognitive.verification.EvidenceSlotGraphCompiler;
import tech.qiantong.qknow.hermes.cognitive.verification.QuestionRequirementSpecCompiler;
import tech.qiantong.qknow.hermes.memory.bitemporal.causal.ActiveSlotLedgerIndex;
import tech.qiantong.qknow.hermes.memory.bitemporal.causal.EpisodicRelationalStateExtractor;
import tech.qiantong.qknow.hermes.memory.bitemporal.causal.PredicateCardinality;
import tech.qiantong.qknow.hermes.memory.bitemporal.causal.StructuredEpisodicFact;
import tech.qiantong.qknow.hermes.memory.bitemporal.causal.TemporalAnchorQueryParser;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.CounterfactualEntityDisambiguator;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.CounterfactualEntityDisambiguator.CandidateEntityProfile;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.DeAliasedTemporalAnchorResolver;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.NeuroSymbolicStateDiffEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.StateDeltaLedgerEntry;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 13.3 (NS-DDV) 双时态状态差分台账、幂等相对时间消歧与 beta > 2 反事实消歧契约单测。
 */
class Phase13_3NeuroSymbolicDiffAndDisambiguationContractTest {

    @Test
    void stateDiffEngineMaterializesExactSignedDeltaAndHandlesSameDayAndTruncationTaint() {
        ActiveSlotLedgerIndex ledger = new ActiveSlotLedgerIndex();
        long day1 = Instant.parse("2023-05-01T10:00:00Z").toEpochMilli();
        long day2 = Instant.parse("2023-05-15T10:00:00Z").toEpochMilli();

        ledger.upsertFact(new StructuredEpisodicFact(
                "f1", "scope-ig", "user", "PERSON", "instagram_followers",
                "250", 250.0, "followers", day1, null, day1, null,
                "sess-1", PredicateCardinality.FUNCTIONAL, "ACTIVE",
                "started with 250 Instagram followers",
                "User: I started with 250 Instagram followers.",
                LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("250 followers", 1024)
        ));
        ledger.upsertFact(new StructuredEpisodicFact(
                "f2", "scope-ig", "user", "PERSON", "instagram_followers",
                "350", 350.0, "followers", day2, null, day2, null,
                "sess-2", PredicateCardinality.FUNCTIONAL, "ACTIVE",
                "reached around 350 followers",
                "User: After two weeks I reached around 350 followers.",
                LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("350 followers", 1024)
        ));

        List<StructuredEpisodicFact> fullChain = ledger.listAllFactsForScope("scope-ig");
        assertEquals(2, fullChain.size());

        NeuroSymbolicStateDiffEngine diffEngine = new NeuroSymbolicStateDiffEngine();
        List<StateDeltaLedgerEntry> deltas = diffEngine.materializeStateDeltas("scope-ig", fullChain, false);
        assertEquals(1, deltas.size());
        StateDeltaLedgerEntry d = deltas.get(0);
        assertEquals(250.0, d.initialNumericValue(), 1e-6);
        assertEquals(350.0, d.finalNumericValue(), 1e-6);
        assertEquals(100.0, d.signedDelta(), 1e-6);
        assertEquals(100.0, d.absoluteDelta(), 1e-6);
        assertEquals(40.0, d.percentageChange(), 1e-4);

        String block = diffEngine.renderDifferentialViewBlock(deltas, 5);
        assertTrue(block.contains("<state_differential_ledger>"));
        assertTrue(block.contains("signed_delta=+100"));

        // 截断污染传播校验
        List<StateDeltaLedgerEntry> tainted = diffEngine.materializeStateDeltas("scope-ig", fullChain, true);
        assertTrue(tainted.get(0).truncationTainted());
        assertTrue(diffEngine.renderDifferentialViewBlock(tainted, 5).contains("TRUNCATION_TAINT_WARNING"));
    }

    @Test
    void temporalAnchorResolverIsStrictlyIdempotentAndGuardsFuturePlans() {
        DeAliasedTemporalAnchorResolver resolver = new DeAliasedTemporalAnchorResolver();
        long sessionMs = Instant.parse("2023-07-15T12:00:00Z").toEpochMilli();
        long refNowMs = Instant.parse("2023-08-05T12:00:00Z").toEpochMilli();

        String raw = "User: I attended the Summer Nights festival three weeks ago.\n"
                + "User: I will go hiking next week.";
        var first = resolver.annotateSessionOnce("sess-s1", raw, sessionMs, refNowMs);
        assertFalse(first.alreadyAnnotatedIdempotent());
        assertEquals(1, first.resolvedSpans().size());
        assertEquals("2023-06-24", first.resolvedSpans().get(0).resolvedIsoDate());
        assertEquals(42L, first.resolvedSpans().get(0).deltaDaysFromRefNow());
        assertTrue(first.annotatedContent().contains("2023-06-24"));
        assertTrue(first.annotatedContent().contains(DeAliasedTemporalAnchorResolver.IDEMPOTENCY_GUARD_TOKEN));

        // 严格幂等律：A_time(A_time(x)) == A_time(x)，绝不再减第二次 21 天！
        var second = resolver.annotateSessionOnce("sess-s1", first.annotatedContent(), sessionMs, refNowMs);
        assertTrue(second.alreadyAnnotatedIdempotent());
        assertEquals(first.annotatedContent(), second.annotatedContent());
        assertEquals(1, second.doubleOffsetHazardsPrevented());
    }

    @Test
    void counterfactualEntityDisambiguatorEnforcesBetaDominanceAndDetects2HopDeadlock() {
        CounterfactualEntityDisambiguator disamb = new CounterfactualEntityDisambiguator();
        List<String> deduped = disamb.deduplicateEntityNames(
                List.of("Kayin State Hluttaw", "Kayin State Hluttaw ", "Kayah State Hluttaw")
        );
        assertEquals(2, deduped.size());
        assertTrue(CounterfactualEntityDisambiguator.computeShannonEntropy("Kayin State Hluttaw") >= 1.5);

        // 构造反事实冲突：干扰实体与查询向量语义接近 (cos ~ 1.0)，但违反题干约束 (V=0.0)；真实实体 V=1.0
        float[] qCtx = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Republican ascendancy Coolidge Plymouth Notch", 1024);
        CandidateEntityProfile distractor = new CandidateEntityProfile("Warren G. Harding", qCtx, 0.0);
        CandidateEntityProfile trueEntity = new CandidateEntityProfile(
                "Calvin Coolidge",
                LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Vice President succeeded after Harding death", 1024),
                1.0
        );

        // 定理 13.3：diam(S^1023) = 2，当 beta = 2.5 > 2 时，真实体必须无条件支配干扰实体
        var receipt = disamb.disambiguate("req-cf", qCtx, List.of(distractor, trueEntity), 2.5, 0.06);
        assertEquals("Calvin Coolidge", receipt.selectedEntity());
        assertEquals(2.5, receipt.symbolicWeightBeta(), 1e-6);

        // 2-hop 早跳死锁下探检测
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler(new TemporalAnchorQueryParser());
        EvidenceSlotGraphCompiler slotCompiler = new EvidenceSlotGraphCompiler();
        EvidenceSlotClosureEngine closureEngine = new EvidenceSlotClosureEngine();
        String twoHopQ = "Where was the president who presided over the Republican ascendancy born?";
        EvidenceSlotGraph g = slotCompiler.compile("req-2hop", twoHopQ, specCompiler.compile(twoHopQ), null, false);
        var deadlock = closureEngine.detectEarlyHopDeadlock(
                g, twoHopQ,
                List.of("Republican_ascendancy", "Warren_G_Harding", "Calvin_Coolidge"),
                List.of("Republican_ascendancy", "Warren_G_Harding"),
                "Warren G. Harding won the 1920 election.",
                0.04
        );
        assertTrue(deadlock.deadlockDetected(), "2-hop 早跳未读 Calvin Coolidge 时必须检出早跳死锁");
        assertTrue(deadlock.unreadCompetingCandidates().contains("Calvin_Coolidge"));
    }

    @Test
    void phase13bTemporalResolverSkipsAssistantEchoesAndRecentLastMonth() {
        DeAliasedTemporalAnchorResolver resolver = new DeAliasedTemporalAnchorResolver();
        // 场景 A (gpt4_85da3956): assistant 回复里出现的 "three weeks ago" 绝不能被钉死为 ResolvedDate
        long sessMs = Instant.parse("2023-07-15T12:00:00Z").toEpochMilli();
        long refNowMs = Instant.parse("2023-08-05T12:00:00Z").toEpochMilli();
        String assistantHallucination = """
                user: I just got back from an amazing day at Universal Studios Hollywood Summer Nights.
                assistant: I didn't know you went to Universal Studios Hollywood three weeks ago.
                """;
        var resA = resolver.annotateSessionOnce("sess-85d", assistantHallucination, sessMs, refNowMs);
        assertTrue(resA.resolvedSpans().isEmpty(), "assistant 行中的相对时间表述绝不能被标成用户事实 ResolvedDate");
        assertFalse(resA.annotatedContent().contains("[ResolvedDate:"));

        // 场景 B (gpt4_2ba83207): 距参考日 5 天内的会话提及 "last month" 时禁止强行钉死为 >30d 的日期
        long recentSessMs = Instant.parse("2023-05-25T12:00:00Z").toEpochMilli();
        long recentRefMs = Instant.parse("2023-05-30T12:00:00Z").toEpochMilli();
        String recentLastMonth = "user: I placed an online order with Thrive Market last month and spent around $150.";
        var resB = resolver.annotateSessionOnce("sess-thrive", recentLastMonth, recentSessMs, recentRefMs);
        assertTrue(resB.resolvedSpans().isEmpty(), "30天窗口内会话的口语 last month 不得钉死为 35 天前而误排除 past month");
        assertFalse(resB.annotatedContent().contains("2023-04-25"));
    }

    @Test
    void phase13bExtractorFiltersAssistantNoiseAndMaterializesReverseFollowerDelta() {
        EpisodicRelationalStateExtractor extractor = new EpisodicRelationalStateExtractor();
        ActiveSlotLedgerIndex ledger = new ActiveSlotLedgerIndex();
        long d1 = Instant.parse("2023-05-01T10:00:00Z").toEpochMilli();
        long d2 = Instant.parse("2023-05-23T19:00:00Z").toEpochMilli();

        String s1 = """
                user: Since the start of the year I started with 250 Instagram followers.
                assistant: To unlock swipe-up you need 10,000+ followers.
                """;
        String s2 = """
                user: After two weeks of posting regularly, I had around 350 followers on Instagram.
                assistant: Congratulations on reaching 350 followers!
                """;
        extractor.extractFromTurn("scope-a112", "sess-1", "user", s1, d1).forEach(ledger::upsertFact);
        extractor.extractFromTurn("scope-a112", "sess-2", "user", s2, d2).forEach(ledger::upsertFact);

        var deltas = new NeuroSymbolicStateDiffEngine().materializeStateDeltas(
                "scope-a112", ledger.listAllFactsForScope("scope-a112"), false
        );
        assertEquals(1, deltas.size(), "必须抽取出 followers 跨会话演化链且屏蔽 assistant 10,000+ 噪音");
        assertEquals(250.0, deltas.get(0).initialNumericValue(), 1e-6);
        assertEquals(350.0, deltas.get(0).finalNumericValue(), 1e-6);
        assertEquals(100.0, deltas.get(0).signedDelta(), 1e-6);
    }
}

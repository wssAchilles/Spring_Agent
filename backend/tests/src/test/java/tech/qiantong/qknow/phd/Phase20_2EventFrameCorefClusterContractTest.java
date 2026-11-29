package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.BiTemporalCalendarAnchorResolver.AnchoredTemporalSpan;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.ChronologicalEventGraphEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.EventFrameCorefClusterer;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.EventFrameCorefClusterer.ClusteringResult;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.EventFrameCorefClusterer.ConsolidatedEventCluster;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.EventFrameCorefClusterer.EventFrameSignature;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.EventFrameCorefClusterer.RawAnchoredRealisMention;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.RealisModalityTemporalGraphEngine;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 20.2 (H-NSCDS v15, EF-CEC) 轮次内指代继承、事件框架共指等价类、属性融合与传递闭包反合并护栏契约单测（定理 20.2）。
 */
class Phase20_2EventFrameCorefClusterContractTest {

    private static RawAnchoredRealisMention mention(
            String id,
            String sessionId,
            LocalDate sessionDate,
            int turnIdx,
            int clauseIdx,
            String clause,
            String prevEntity,
            EventFrameSignature prevFrame,
            float[] prevVec
    ) {
        LocalDate refDate = LocalDate.of(2023, 5, 1);
        AnchoredTemporalSpan span = BiTemporalCalendarAnchorResolver.resolveClauseAnchors(
                clause, sessionDate, refDate, false);
        float[] vec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(clause, 1024);
        EventFrameSignature frame = EventFrameCorefClusterer.extractEventFrame(
                clause, prevEntity, prevFrame, vec, prevVec);
        String ent = RealisModalityTemporalGraphEngine.extractPrimaryEntityLabel(clause);
        String key = RealisModalityTemporalGraphEngine.canonicalizeKey(ent.isBlank() ? clause : ent);
        return new RawAnchoredRealisMention(
                id, sessionId, sessionDate, turnIdx, clauseIdx, clause, clause, ent, key,
                span, frame, vec, 0.72, 2
        );
    }

    @Test
    void mergesIntraTurnAnaphoricAndSceneSharedMentionsWithUnitCentroidInvariance() {
        String s0ClauseA = "My cousin Emily and her partner got married at a lovely rooftop garden last weekend.";
        String s0ClauseB = "It was the best wedding ceremony I attended at a rooftop garden in years.";
        String s2ClauseC = "My friend Emily finally got to tie the knot with her partner Sarah at the rooftop garden earlier.";

        RawAnchoredRealisMention m1 = mention("m1", "s0", LocalDate.of(2023, 1, 10), 6, 0,
                s0ClauseA, "", null, null);
        RawAnchoredRealisMention m2 = mention("m2", "s0", LocalDate.of(2023, 1, 10), 6, 1,
                s0ClauseB, m1.entityLabel(), m1.frame(), m1.unitVec1024());
        RawAnchoredRealisMention m3 = mention("m3", "s2", LocalDate.of(2023, 1, 15), 0, 0,
                s2ClauseC, "", null, null);

        // m2 无专名但通过轮次内指代继承与介词短语语法抽取出 rooftop garden
        assertTrue(m2.frame().anaphoricallyInherited());
        assertTrue(m1.frame().venueOrSceneNgrams().contains("rooftop garden"));
        assertTrue(m3.frame().venueOrSceneNgrams().contains("rooftop garden"));

        ClusteringResult res = EventFrameCorefClusterer.clusterIntoEquivalenceClasses(
                List.of(m1, m2, m3),
                ChronologicalEventGraphEngine.TemporalQueryIntent.ENUMERATION_WITH_WITNESSES,
                true
        );

        assertEquals(1, res.clusters().size(), "同一事件的三条跨会话/匿名回指提及必须归并为一个等价类");
        assertEquals(2, res.duplicatesMerged());
        ConsolidatedEventCluster cluster = res.clusters().get(0);
        assertEquals(3, cluster.mentionCount());
        assertTrue(cluster.primaryEntityLabel().contains("Sarah"));
        assertEquals(List.of("s0", "s2"), cluster.provenanceSessionIds());

        // 校验 S^1023 单位质心 L2 范数
        float[] mu = cluster.unitCentroid1024();
        assertEquals(1024, mu.length);
        double normSq = 0.0;
        for (float v : mu) {
            normSq += (double) v * v;
        }
        assertTrue(Math.abs(Math.sqrt(normSq) - 1.0) < 1e-5, "融合质心必须严格落在单位超球面 S^1023 上");
    }

    @Test
    void enforcesAntiOvermergeGuardForDisjointEntitiesAndDistinctExactDates() {
        // 1. 虽共享场景短语 rooftop garden，但具名专名互不相交（Emily vs Rachel）-> 严格阻断合并
        RawAnchoredRealisMention emily = mention("e1", "s0", LocalDate.of(2023, 1, 10), 0, 0,
                "Emily's wedding ceremony took place at a rooftop garden today.", "", null, null);
        RawAnchoredRealisMention rachel = mention("e2", "s1", LocalDate.of(2023, 1, 10), 0, 0,
                "Rachel's wedding ceremony also took place at a rooftop garden today.", "", null, null);

        ClusteringResult disjointEntRes = EventFrameCorefClusterer.clusterIntoEquivalenceClasses(
                List.of(emily, rachel),
                ChronologicalEventGraphEngine.TemporalQueryIntent.ENUMERATION_WITH_WITNESSES,
                true
        );
        assertEquals(2, disjointEntRes.clusters().size(), "互不相交具名实体绝不可因场景重合而误合并");
        assertTrue(disjointEntRes.antiOvermergeBlocks() >= 1);

        // 2. 同论元同航司但在两个高置信精确不同日期起飞（2023-01-15 vs 2023-02-20）-> 消除 Barhom 22% 异时误并
        RawAnchoredRealisMention flightJan = mention("f1", "s1", LocalDate.of(2023, 1, 15), 0, 0,
                "I took a flight on Delta Air Lines from Boston to Atlanta on January 15, 2023.", "", null, null);
        RawAnchoredRealisMention flightFeb = mention("f2", "s2", LocalDate.of(2023, 2, 20), 0, 0,
                "I took a flight on Delta Air Lines from Boston to Atlanta on February 20, 2023.", "", null, null);

        ClusteringResult distinctDateRes = EventFrameCorefClusterer.clusterIntoEquivalenceClasses(
                List.of(flightJan, flightFeb),
                ChronologicalEventGraphEngine.TemporalQueryIntent.CHRONOLOGICAL_ORDERING,
                true
        );
        assertEquals(2, distinctDateRes.clusters().size(), "高置信精确不同日期的同类事件绝不允许错合并");
        assertTrue(distinctDateRes.antiOvermergeBlocks() >= 1);
    }

    @Test
    void eliminatesRepeatedCountingAcrossFourMentionsOfThreeDistinctEvents() {
        // 4 条提及对应 3 场真实事件（第 1 场跨会话被匿名指代与具名各提 1 次）
        RawAnchoredRealisMention w1Anon = mention("w1a", "s0", LocalDate.of(2023, 1, 10), 2, 0,
                "I attended my college roommate's wedding at a rooftop garden recently.", "", null, null);
        RawAnchoredRealisMention w1Named = mention("w1b", "s2", LocalDate.of(2023, 1, 14), 0, 0,
                "It was wonderful watching Emily marry Sarah at the rooftop garden.", "", null, null);
        RawAnchoredRealisMention w2 = mention("w2", "s3", LocalDate.of(2023, 2, 5), 1, 0,
                "We celebrated Chloe's wedding at a countryside vineyard today.", "", null, null);
        RawAnchoredRealisMention w3 = mention("w3", "s4", LocalDate.of(2023, 3, 2), 1, 0,
                "I flew south for Hannah's wedding at a rustic barn today.", "", null, null);

        ClusteringResult countRes = EventFrameCorefClusterer.clusterIntoEquivalenceClasses(
                List.of(w1Anon, w1Named, w2, w3),
                ChronologicalEventGraphEngine.TemporalQueryIntent.ENUMERATION_WITH_WITNESSES,
                true
        );
        assertEquals(3, countRes.clusters().size(), "4 条提及对应 3 场真实婚礼，聚类数必须严格收敛至 K*=3");
        assertEquals(1, countRes.duplicatesMerged());
    }
}

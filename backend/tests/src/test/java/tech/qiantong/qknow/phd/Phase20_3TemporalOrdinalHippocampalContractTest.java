package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.memory.bitemporal.BiTemporalHippocampalGraphEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.BiTemporalHyperEdge;
import tech.qiantong.qknow.hermes.memory.bitemporal.HippocampalVertex;
import tech.qiantong.qknow.hermes.memory.bitemporal.HippocampalVertexTier;
import tech.qiantong.qknow.hermes.memory.bitemporal.OrdinalEventChainReceipt;
import tech.qiantong.qknow.hermes.memory.bitemporal.TemporalPartialOrderRelation;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.DeAliasedTemporalAnchorResolver;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.ProvenanceAnnotatedSession;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.SpeakerProvenanceCalendarEngine;
import tech.qiantong.qknow.hermes.memory.bitemporal.differential.TemporalOrdinalEventGraphEngine;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 20.3 (H-NSCDS v15, TO-PCM) 双时态海马体序数偏序边挂载、防 3-环势函数 DAG
 * 与既有海马体 PPR 零回归契约单测（定理 20.3）。
 */
class Phase20_3TemporalOrdinalHippocampalContractTest {

    @Test
    void enforcesAcyclicPotentialOrderingEvenUnderRetrospectiveOverlappingIntervals() {
        SpeakerProvenanceCalendarEngine cal = new SpeakerProvenanceCalendarEngine(new DeAliasedTemporalAnchorResolver());
        TemporalOrdinalEventGraphEngine toCeg = new TemporalOrdinalEventGraphEngine();
        BiTemporalHippocampalGraphEngine hippo = new BiTemporalHippocampalGraphEngine();
        long refMs = System.currentTimeMillis();

        // 构造倒叙重叠区间三元组：
        // S_late_say [2023-03-20] 追述宽区间 "in March 2023" (I_u = [03-01, 03-31], t_say = 03-20 > t_say(w))
        // S_v [2023-03-03] 述精确事件 on March 3, 2023 (I_v = [03-03, 03-03])
        // S_w [2023-03-10] 述精确事件 on March 10, 2023 (I_w = [03-10, 03-10])
        List<ProvenanceAnnotatedSession> sessions = List.of(
                cal.annotateFullSessionOnce("s_v",
                        "User: I switched my health insurance carrier to BlueCross on March 3, 2023.",
                        "2023/03/03 (Fri) 10:00", refMs - 86400_000L * 30, refMs),
                cal.annotateFullSessionOnce("s_w",
                        "User: I upgraded my health insurance coverage to ApexCare on March 10, 2023.",
                        "2023/03/10 (Fri) 11:00", refMs - 86400_000L * 23, refMs),
                cal.annotateFullSessionOnce("s_u",
                        "User: I initially reviewed my health insurance carrier in March 2023 before upgrading.",
                        "2023/03/20 (Mon) 12:00", refMs - 86400_000L * 13, refMs)
        );

        var receipt = toCeg.buildTemporalOrdinalGraph(
                "req-3cycle-guard",
                "What is my current health insurance carrier?",
                null,
                sessions,
                LocalDate.of(2023, 4, 1),
                hippo,
                true, true, true, 18
        );

        OrdinalEventChainReceipt chain = receipt.ordinalChainReceipt();
        assertNotNull(chain);
        assertTrue(chain.acyclicVerified(), "由势函数 Phi=(occurDate, firstSayDate) 诱导的双时态偏序图必须 100% 无环");
        assertTrue(receipt.renderedUnifiedGraphBlock().contains("ApexCare"), "最终权威状态应保底锁定 March 10 ApexCare");
        assertTrue(receipt.supersededStateCount() >= 1);
    }

    @Test
    void materializesPrecedesConcurrentSupersedesAndRespectsBiTemporalSlice() {
        BiTemporalHippocampalGraphEngine hippo = new BiTemporalHippocampalGraphEngine();
        float[] vec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("temporal ordinal edge", 1024);

        long d1 = LocalDate.of(2023, 1, 10).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        long d2 = LocalDate.of(2023, 1, 26).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        long d3 = LocalDate.of(2023, 2, 15).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        long tx1 = d2 + 1000L;
        long tx2 = d3 + 1000L;

        BiTemporalHyperEdge e12 = hippo.ingestOrdinalPartialOrderEdge(
                "chain-1", "evt_1", "evt_2", TemporalPartialOrderRelation.PRECEDES,
                vec, d2, tx1, "s1", null, 16L
        );
        BiTemporalHyperEdge e22b = hippo.ingestOrdinalPartialOrderEdge(
                "chain-1", "evt_2", "evt_2b", TemporalPartialOrderRelation.CONCURRENT_WITH,
                vec, d2, tx1, "s1", null, 0L
        );
        BiTemporalHyperEdge e23 = hippo.ingestOrdinalPartialOrderEdge(
                "chain-1", "evt_2", "evt_3", TemporalPartialOrderRelation.PRECEDES,
                vec, d3, tx2, "s2", null, 20L
        );
        BiTemporalHyperEdge sup13 = hippo.ingestOrdinalPartialOrderEdge(
                "chain-1", "evt_1", "evt_3", TemporalPartialOrderRelation.SUPERSEDES,
                vec, d3, tx2, "s2", e12.edgeId(), 36L
        );

        assertTrue(e12.verifyMac("hermes-hippocampal-bitemporal-secret"));
        assertTrue(e22b.verifyMac("hermes-hippocampal-bitemporal-secret"));
        assertTrue(e23.verifyMac("hermes-hippocampal-bitemporal-secret"));
        assertTrue(sup13.verifyMac("hermes-hippocampal-bitemporal-secret"));

        Map<String, LocalDate> anchors = Map.of(
                "evt_1", LocalDate.of(2023, 1, 10),
                "evt_2", LocalDate.of(2023, 1, 26),
                "evt_2b", LocalDate.of(2023, 1, 26),
                "evt_3", LocalDate.of(2023, 2, 15)
        );

        // 在早期截面 tx1 只应可见 e12 与 e22b，evt_3 尚未被认知
        OrdinalEventChainReceipt earlySlice = hippo.materializeOrdinalEventChain(
                "chain-1", List.of("evt_1", "evt_2", "evt_2b"), anchors, d2, tx1);
        assertTrue(earlySlice.acyclicVerified());
        assertEquals("evt_1", earlySlice.earliestNodeId());
        assertEquals(2, earlySlice.partialOrderEdges().size());
        assertEquals(1, earlySlice.concurrentClusters().size());

        // 在终期截面 tx2 应物化完整 4 条边，evt_1 为最早，evt_3 为最新权威态
        OrdinalEventChainReceipt fullSlice = hippo.materializeOrdinalEventChain(
                "chain-1", List.of("evt_1", "evt_2", "evt_2b", "evt_3"), anchors, d3, tx2);
        assertTrue(fullSlice.acyclicVerified());
        assertEquals("evt_1", fullSlice.earliestNodeId());
        assertEquals("evt_3", fullSlice.latestAuthoritativeNodeId());
        assertEquals(4, fullSlice.partialOrderEdges().size());
        assertTrue(fullSlice.orderedEventNodeIds().indexOf("evt_1")
                < fullSlice.orderedEventNodeIds().indexOf("evt_2"));
        assertTrue(fullSlice.orderedEventNodeIds().indexOf("evt_2")
                < fullSlice.orderedEventNodeIds().indexOf("evt_3"));
    }

    @Test
    void keepsExistingHippocampalPprAndReversibleRollbackZeroRegression() {
        BiTemporalHippocampalGraphEngine hippo = new BiTemporalHippocampalGraphEngine();
        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Alpha entity passage query", 1024);
        float[] pVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Alpha entity grounded in passage p1", 1024);
        float[] eVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Alpha entity", 1024);

        hippo.upsertVertex(new HippocampalVertex("ent_alpha", "Alpha entity", HippocampalVertexTier.PHRASE_ENTITY, eVec));
        hippo.upsertVertex(new HippocampalVertex("pass_1", "Alpha entity grounded in passage p1", HippocampalVertexTier.PASSAGE_EPISODE, pVec));

        long nowMs = 1_700_000_000_000L;
        hippo.ingestFactEdge("ent_alpha", "pass_1", "APPEARS_IN", false, pVec, nowMs, nowMs, "doc1");

        var beforeProbe = hippo.probeIterativeSubgraph("q1", "Alpha entity passage query", qVec, nowMs, nowMs, 3);
        assertFalse(beforeProbe.recalledPassageIds().isEmpty());
        List<String> baselineIds = beforeProbe.recalledPassageIds();

        // 注入多条 TEMPORAL_ 序数元边，必须对已有二分图 PPR 召回序数与残差 0 扰动
        hippo.ingestOrdinalPartialOrderEdge("chain-ppr", "ent_alpha", "pass_1",
                TemporalPartialOrderRelation.PRECEDES, pVec, nowMs, nowMs, "doc1", null, 5L);
        var afterProbe = hippo.probeIterativeSubgraph("q1", "Alpha entity passage query", qVec, nowMs, nowMs, 3);
        assertEquals(baselineIds, afterProbe.recalledPassageIds());
        assertEquals(beforeProbe.pprIterations(), afterProbe.pprIterations());
        assertEquals(beforeProbe.pprL1Residual(), afterProbe.pprL1Residual(), 1e-9);
    }
}

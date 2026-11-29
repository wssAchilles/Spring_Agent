package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.flow.stategraph.engine.BridgeContractGate;
import tech.qiantong.qknow.hermes.flow.stategraph.engine.ScopedNodeContextView;
import tech.qiantong.qknow.hermes.memory.hybrid.Bm25HypersphericalHybridIndex;
import tech.qiantong.qknow.hermes.memory.multihop.HypersphericalMultiHopPprWavefrontEngine;
import tech.qiantong.qknow.hermes.memory.multihop.HypersphericalMultiHopPprWavefrontEngine.WavefrontPassageDoc;
import tech.qiantong.qknow.hermes.memory.multihop.MultiHopWavefrontBundle;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 13.1 (H-PMSE) 超球面分通道自适应 PPR 与残差正交波前多跳子图预扩展契约单测。
 */
class Phase13_1HypersphericalMultiHopPprWavefrontContractTest {

    @Test
    void residualSphericalQueryMaintainsUnitNormAndReducesRedundancyWithPreviousHop() {
        float[] q0 = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(
                "Which network broadcasts the show created in Brunei?", 1024);
        float[] hop1Doc = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(
                "General Santos City sits on Sarangani Bay in the Philippines.", 1024);
        float[] bridge = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(
                "Sarangani Bay Brunei embassy", 1024);

        float[] q1 = HypersphericalMultiHopPprWavefrontEngine.computeResidualSphericalQuery(
                q0, hop1Doc, bridge,
                HypersphericalMultiHopPprWavefrontEngine.DEFAULT_ORTHOGONAL_GAMMA,
                HypersphericalMultiHopPprWavefrontEngine.DEFAULT_BRIDGE_ETA
        );
        assertEquals(1024, q1.length);

        double normSq = 0.0;
        double dotQ0Hop = 0.0;
        double dotQ1Hop = 0.0;
        double dotQ1Bridge = 0.0;
        for (int i = 0; i < 1024; i++) {
            normSq += (double) q1[i] * q1[i];
            dotQ0Hop += (double) q0[i] * hop1Doc[i];
            dotQ1Hop += (double) q1[i] * hop1Doc[i];
            dotQ1Bridge += (double) q1[i] * bridge[i];
        }
        assertEquals(1.0, Math.sqrt(normSq), 1e-5, "条件残差正交查询向量必须严格保持 S^1023 单位范数");
        assertTrue(dotQ1Bridge > 0.20, "残差投影必须强化下一跳桥接实体对齐方向");
        if (dotQ0Hop > 0.05) {
            assertTrue(dotQ1Hop < dotQ0Hop + 0.15, "正交抑制项应遏制对已读源跳的无谓回环重召回");
        }
    }

    @Test
    void zeroLlmWavefrontExpandsMultiHopChainPreservingZone0Sha256AndBoundedBeam() {
        String zone0SysPrompt = "You are H-NSCDS v8 research agent. Strictly lock Zone-0 prefix.";
        String expectedSha = ScopedNodeContextView.computeSha256(zone0SysPrompt);

        List<WavefrontPassageDoc> docs = List.of(
                new WavefrontPassageDoc("Doc_City", "General Santos City lies beside Sarangani Bay.", ""),
                new WavefrontPassageDoc("Doc_Bay", "Sarangani Bay is a coastal bay where Brunei Darussalam maintains an embassy.", ""),
                new WavefrontPassageDoc("Doc_Show", "Brunei Darussalam aired its own version titled The Biggest Loser Asia Brunei.", ""),
                new WavefrontPassageDoc("Doc_Network", "The Biggest Loser Asia Brunei is broadcast on NBC Universal network.", ""),
                new WavefrontPassageDoc("Doc_Distractor", "Tokyo Tower is a communications tower in Minato, Tokyo.", "")
        );
        Bm25HypersphericalHybridIndex hybridIndex = new Bm25HypersphericalHybridIndex();
        for (WavefrontPassageDoc d : docs) {
            hybridIndex.indexDocument(d.title(), d.content(), d.timestampStr(),
                    t -> LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(t, 1024));
        }

        String question = "Which television network broadcasts the version of the show from the country with an embassy on the bay where General Santos City sits?";
        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(question, 1024);

        HypersphericalMultiHopPprWavefrontEngine engine = new HypersphericalMultiHopPprWavefrontEngine(
                new BridgeContractGate(), null
        );
        MultiHopWavefrontBundle bundle = engine.expandWavefront(
                "req-hpmse-4hop", question, qVec, docs, hybridIndex, null,
                zone0SysPrompt, System.currentTimeMillis(), 4, 2800, false
        );

        assertTrue(bundle.receipt().zone0PrefixIntact(), "H-PMSE 波前扩展严禁修改 Zone-0 前缀");
        assertEquals(expectedSha, ScopedNodeContextView.computeSha256(zone0SysPrompt));
        assertTrue(bundle.receipt().pprIterations() >= 1 && bundle.receipt().pprIterations() <= 12,
                "分通道归一化幂迭代 PPR 必须在有界步数 t<=12 内收敛");
        assertEquals(2, bundle.receipt().beamWidthCap());
        assertTrue(bundle.expandedTitles().size() >= 2);
        assertTrue(bundle.renderedPromptBlock().contains("<h_pmse_wavefront_bundle"));
    }

    @Test
    void datedEpisodicWavefrontSortsSessionsChronologicallyForLongMemEval() {
        List<WavefrontPassageDoc> datedSessions = List.of(
                new WavefrontPassageDoc("sess_later", "User said: Now I reached 350 Instagram followers.", "2023/06/20 10:00"),
                new WavefrontPassageDoc("sess_early", "User said: I started the year with 250 Instagram followers.", "2023/06/01 10:00"),
                new WavefrontPassageDoc("sess_noise", "Assistant talked about gardening soil tips.", "2023/06/10 10:00")
        );
        Bm25HypersphericalHybridIndex hybridIndex = new Bm25HypersphericalHybridIndex();
        for (WavefrontPassageDoc d : datedSessions) {
            hybridIndex.indexDocument(d.title(), d.content(), d.timestampStr(),
                    t -> LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(t, 1024));
        }
        String q = "How many Instagram followers did I gain from start to end?";
        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(q, 1024);

        HypersphericalMultiHopPprWavefrontEngine engine = new HypersphericalMultiHopPprWavefrontEngine();
        MultiHopWavefrontBundle bundle = engine.expandWavefront(
                "req-dated-wave", q, qVec, datedSessions, hybridIndex, null,
                "SYS", System.currentTimeMillis(), 3, 3200, true
        );
        assertTrue(bundle.receipt().datedEpisodicMode());
        assertTrue(bundle.renderedPromptBlock().contains("mode=\"chronological_episodic\""));
        int idxEarly = bundle.renderedPromptBlock().indexOf("2023/06/01");
        int idxLater = bundle.renderedPromptBlock().indexOf("2023/06/20");
        assertTrue(idxEarly >= 0 && idxLater > idxEarly, "多会话时间模式下必须严格按会话时间升序排列");
    }
}

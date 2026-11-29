package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.composition.CompiledWorkspacePlan;
import tech.qiantong.qknow.hermes.cognitive.composition.ManifoldConditionedWorkspaceCompiler;
import tech.qiantong.qknow.hermes.cognitive.composition.WorkspaceClusterProfile;
import tech.qiantong.qknow.hermes.cognitive.composition.WorkspacePromptSegment;
import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 14.1 (MCWC) 流形条件工作空间与最小充分前缀编译器契约单测。
 */
class Phase14_1ManifoldWorkspaceCompilerContractTest {

    @Test
    void compilesCompactByteLockedClusterPrefixesAndCompressesV8ByOver65Percent() {
        ManifoldConditionedWorkspaceCompiler compiler = new ManifoldConditionedWorkspaceCompiler();

        float[] qTab = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("What is the total average viewership?", 1024);
        CompiledWorkspacePlan tab1 = compiler.compile("t1", "What is the total average viewership?", qTab, true, false, 0, 1);
        CompiledWorkspacePlan tab2 = compiler.compile("t2", "Calculate Pearson correlation coefficient", qTab, true, false, 0, 1);

        assertEquals(WorkspaceClusterProfile.TABULAR_QUANTITATIVE, tab1.cluster());
        assertEquals(WorkspaceClusterProfile.TABULAR_QUANTITATIVE, tab2.cluster());
        assertEquals(tab1.frozenPrefix().sha256(), tab2.frozenPrefix().sha256(), "同簇所有样本 Zone-0 前缀 SHA-256 必须 100% 字节锁死");
        assertTrue(tab1.compiledPromptChars() <= ManifoldConditionedWorkspaceCompiler.MAX_CLUSTER_PROMPT_CHARS);
        assertTrue(tab1.compressionRatioVsV8() >= 0.65, "相对 v8 6885 chars 前缀压缩率必须 >= 65%");

        // 校验密封分段契约 (FrozenClusterPrefixSegment vs DynamicSuffixSegment)
        WorkspacePromptSegment frozen = tab1.frozenPrefix();
        WorkspacePromptSegment dynamic = new WorkspacePromptSegment.DynamicSuffixSegment("cdha_contract", "Check col MPs.");
        assertTrue(frozen instanceof WorkspacePromptSegment.FrozenClusterPrefixSegment);
        assertTrue(dynamic instanceof WorkspacePromptSegment.DynamicSuffixSegment);
    }

    @Test
    void clusterActivationMasksEnforceSparseMinimalSufficiencyAcrossDomains() {
        ManifoldConditionedWorkspaceCompiler compiler = new ManifoldConditionedWorkspaceCompiler();

        // 1. LongMemEval 普通计数题：严禁离线 LSH HIB-OD，且不触发无关 NS-DDV 差分台账
        float[] qMemCount = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("How many health devices do I use?", 1024);
        CompiledWorkspacePlan memCount = compiler.compile(
                "m1", "How many health-related devices do I use daily?", qMemCount, false, true, 5, 1
        );
        assertEquals(WorkspaceClusterProfile.TEMPORAL_EPISODIC, memCount.cluster());
        assertEquals(DeepSeekReasoningEffort.LOW, memCount.turn0EffortFloor());
        assertFalse(memCount.activationMask().allowTurn0NoneEffort());
        assertFalse(memCount.activationMask().hibOdLossyDistillEnabled());
        assertFalse(memCount.activationMask().nsDdvDiffLedgerEnabled(), "普通计数题禁止注入 NS-DDV 差分台账");

        // 2. LongMemEval 增量演化题 + past month 窗口：仅增量题启差分，past month 屏蔽反对称锚定
        CompiledWorkspacePlan memGrowth = compiler.compile(
                "m2", "What was the approximate increase in Instagram followers in past month?", qMemCount, false, true, 4, 1
        );
        assertTrue(memGrowth.activationMask().nsDdvDiffLedgerEnabled());
        assertFalse(memGrowth.activationMask().nsDdvTemporalDealiasEnabled(), "past month 窗口不启用模糊去混叠避免反差错排");

        // 3. 多跳图谱推理簇：Turn-0 地板为 LOW、强迫 minToolCalls >= 1 且预展封顶 3 篇
        float[] qHop = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Who broadcast the show from the country on the bay?", 1024);
        CompiledWorkspacePlan mh3 = compiler.compile("h3", "Multi-hop 3-hop chain", qHop, false, false, 18, 3);
        assertEquals(WorkspaceClusterProfile.MULTI_HOP_GRAPH, mh3.cluster());
        assertEquals(DeepSeekReasoningEffort.LOW, mh3.turn0EffortFloor());
        assertTrue(mh3.activationMask().hPmseWavefrontEnabled());
        assertEquals(3, mh3.activationMask().maxTurn0PrefetchDocs());
        assertEquals(1, mh3.activationMask().minRequiredToolCalls());

        // 校验全部 4 个簇前缀字符上限与 >=65% 压缩率，以及关键格式与批读规则
        for (WorkspaceClusterProfile cluster : WorkspaceClusterProfile.values()) {
            WorkspacePromptSegment.FrozenClusterPrefixSegment seg = compiler.getFrozenPrefix(cluster);
            assertNotNull(seg, "簇前缀缺失: " + cluster);
            assertTrue(seg.content().length() <= ManifoldConditionedWorkspaceCompiler.MAX_CLUSTER_PROMPT_CHARS,
                    "簇前缀超出硬上限 2400: " + cluster + " len=" + seg.content().length());
            double ratio = 1.0 - ((double) seg.content().length() / ManifoldConditionedWorkspaceCompiler.V8_MONOLITHIC_PROMPT_CHAR_BASELINE);
            assertTrue(ratio >= 0.65, "簇压缩率低于 65%: " + cluster + " ratio=" + ratio);
        }
        String temporalPrompt = compiler.getFrozenPrefix(WorkspaceClusterProfile.TEMPORAL_EPISODIC).content();
        assertTrue(temporalPrompt.contains("my closet"), "TEMPORAL_EPISODIC 须约束第一人称位置表达");
        assertTrue(temporalPrompt.contains("3 weeks ago"), "TEMPORAL_EPISODIC 须约束保留相对时间后缀");
        assertTrue(temporalPrompt.contains("Thrive Market"), "TEMPORAL_EPISODIC 须约束禁止附加金额/括号尾缀");
        String multiHopPrompt = compiler.getFrozenPrefix(WorkspaceClusterProfile.MULTI_HOP_GRAPH).content();
        assertTrue(multiHopPrompt.contains("batch_read_passages"), "MULTI_HOP_GRAPH 须引导多篇并读");

        Map<String, Object> stats = compiler.getTelemetryStats();
        assertEquals(3L, ((Number) stats.get("totalCompilations")).longValue());
        assertEquals(0L, ((Number) stats.get("zone0ClusterPrefixViolations")).longValue());
    }
}

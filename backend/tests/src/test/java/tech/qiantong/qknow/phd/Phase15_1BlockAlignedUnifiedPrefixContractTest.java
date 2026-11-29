package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.composition.BlockAlignedUnifiedPrefixFuser;
import tech.qiantong.qknow.hermes.cognitive.composition.CompiledWorkspacePlan;
import tech.qiantong.qknow.hermes.cognitive.composition.ManifoldConditionedWorkspaceCompiler;
import tech.qiantong.qknow.hermes.cognitive.composition.ToolFloorGateDecision;
import tech.qiantong.qknow.hermes.cognitive.composition.UnifiedPrefixBundle;
import tech.qiantong.qknow.hermes.cognitive.composition.WorkspaceClusterProfile;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 15.1 (BUPF) 128-Token 块对齐单根前缀融合、2-Sample 预热调度与最小工具调用硬门禁契约单测。
 */
class Phase15_1BlockAlignedUnifiedPrefixContractTest {

    @Test
    void fusesAllFourClustersIntoSingle128TokenAlignedRootPrefixWithIdenticalSha256() {
        ManifoldConditionedWorkspaceCompiler compiler = new ManifoldConditionedWorkspaceCompiler();
        BlockAlignedUnifiedPrefixFuser fuser = new BlockAlignedUnifiedPrefixFuser();

        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Compare growth metrics across hops", 1024);
        CompiledWorkspacePlan mh = compiler.compile("r-mh", "Who founded the network in the city?", qVec, false, false, 12, 3);
        CompiledWorkspacePlan mem = compiler.compile("r-mem", "How many weeks ago did I go?", qVec, false, true, 5, 1);
        CompiledWorkspacePlan tab = compiler.compile("r-tab", "What is the total average?", qVec, true, false, 0, 1);
        CompiledWorkspacePlan df = compiler.compile("r-df", "What is the capital?", qVec, false, false, 2, 1);

        List<String> tools = List.of("search_hippocampal_graph", "read_passage_chunk", "batch_read_passages", "compute_table_metric", "execute_verified_codeact");
        UnifiedPrefixBundle bMh = fuser.fuse(mh, tools);
        UnifiedPrefixBundle bMem = fuser.fuse(mem, tools);
        UnifiedPrefixBundle bTab = fuser.fuse(tab, tools);
        UnifiedPrefixBundle bDf = fuser.fuse(df, tools);

        // 1. 跨 4 簇必须保持 100% 同一 SHA-256 与同一字节单根前缀
        assertEquals(bMh.rootSha256(), bMem.rootSha256());
        assertEquals(bMh.rootSha256(), bTab.rootSha256());
        assertEquals(bMh.rootSha256(), bDf.rootSha256());
        assertEquals(bMh.alignedRootSystemPrompt(), bTab.alignedRootSystemPrompt());

        // 2. 严格满足 128-Token（兼顾 64-Token）块整数倍对齐且无长度膨胀
        assertTrue(bMh.exact128TokenBlockAligned(), "单根前缀须精确对齐 128-Token 块整数倍");
        assertEquals(0, bMh.estimatedRootTokens() % BlockAlignedUnifiedPrefixFuser.UNIFIED_CACHE_BLOCK_TOKENS);
        assertEquals(0, bMh.estimatedRootTokens() % 64);
        assertTrue(bMh.aligned128TokenBlocks() >= 1);
        assertTrue(bMh.alignedRootSystemPrompt().length() < 2000);

        // 3. 簇特化微指令严格 <= MAX_CLUSTER_DIRECTIVE_CHARS 且双层置顶有效 SystemPrompt 保留强规则且 < 2400 字符
        for (UnifiedPrefixBundle b : List.of(bMh, bMem, bTab, bDf)) {
            assertNotNull(b.clusterDirectiveSuffix());
            assertTrue(b.clusterDirectiveSuffix().content().length() <= BlockAlignedUnifiedPrefixFuser.MAX_CLUSTER_DIRECTIVE_CHARS,
                    "簇规则超长: " + b.cluster() + " len=" + b.clusterDirectiveSuffix().content().length());
            assertTrue(b.effectiveSystemPrompt().length() < 2400,
                    "双层合成 SystemMessage 超出 2400: " + b.cluster() + " len=" + b.effectiveSystemPrompt().length());
            assertEquals(1, b.minRequiredToolCalls());
        }
        assertTrue(bTab.effectiveSystemPrompt().contains("y_references = [[...]]"));
        assertTrue(bMem.effectiveSystemPrompt().contains("Thrive Market"));
        assertTrue(bMh.effectiveSystemPrompt().contains("never `\"yes\"`/`\"no\"`"));
        assertNotEquals(bMh.clusterDirectiveSuffix().content(), bTab.clusterDirectiveSuffix().content());
    }

    @Test
    void enforcesMinimumToolCallFloorAndPlansTwoSampleWarmupWithClusterAffinity() {
        ManifoldConditionedWorkspaceCompiler compiler = new ManifoldConditionedWorkspaceCompiler();
        BlockAlignedUnifiedPrefixFuser fuser = new BlockAlignedUnifiedPrefixFuser();
        CompiledWorkspacePlan mh = compiler.compile("r-tc0", "University of the state having Fort Hill?", null, false, false, 16, 4);

        // 1. tc=0 裸答早停必须被确定性阻断
        ToolFloorGateDecision blocked = fuser.evaluateMinimumToolFloor(
                "r-tc0", 1, 0, false, false, false, mh.activationMask()
        );
        assertTrue(blocked.blockedPrematureFinalization(), "tc=0 零工具早停必须被 BUPF 硬门禁拦截");
        assertTrue(blocked.mandatoryToolDirective().contains("BUPF Minimum Tool Floor Enforced"));

        // 2. 已有 toolCallCount >= 1、高危探测或 direct LLM 时均应放行
        assertFalse(fuser.evaluateMinimumToolFloor("r-tc1", 2, 1, false, false, false, mh.activationMask()).blockedPrematureFinalization());
        assertFalse(fuser.evaluateMinimumToolFloor("r-hr", 1, 0, false, false, true, mh.activationMask()).blockedPrematureFinalization());
        assertFalse(fuser.evaluateMinimumToolFloor("r-b0", 1, 0, false, true, false, mh.activationMask()).blockedPrematureFinalization());

        // 3. 2-Sample Warmup Head + 簇亲和调度必须无样本丢失/重复
        record Item(String id, WorkspaceClusterProfile c) {}
        List<Item> input = List.of(
                new Item("1", WorkspaceClusterProfile.MULTI_HOP_GRAPH),
                new Item("2", WorkspaceClusterProfile.TABULAR_QUANTITATIVE),
                new Item("3", WorkspaceClusterProfile.TEMPORAL_EPISODIC),
                new Item("4", WorkspaceClusterProfile.MULTI_HOP_GRAPH),
                new Item("5", WorkspaceClusterProfile.TEMPORAL_EPISODIC),
                new Item("6", WorkspaceClusterProfile.DIRECT_FACTUAL)
        );
        var schedule = fuser.planCacheWarmupSchedule(input, Item::c);
        assertEquals(2, schedule.warmupHead().size());
        assertEquals(4, schedule.affinityOrderedTail().size());

        List<String> combined = new ArrayList<>();
        schedule.warmupHead().forEach(x -> combined.add(x.id()));
        schedule.affinityOrderedTail().forEach(x -> combined.add(x.id()));
        assertEquals(6, combined.size());
        assertEquals(6, combined.stream().distinct().count());

        Map<String, Object> stats = fuser.getTelemetryStats();
        assertEquals(1L, ((Number) stats.get("tc0FloorInterceptions")).longValue());
        assertEquals(1L, ((Number) stats.get("warmupBatchesPlanned")).longValue());
        assertEquals(0L, ((Number) stats.get("rootAlignmentViolations")).longValue());
    }
}

package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.composition.CompiledWorkspacePlan;
import tech.qiantong.qknow.hermes.cognitive.composition.ManifoldConditionedWorkspaceCompiler;
import tech.qiantong.qknow.hermes.cognitive.composition.ModuleActivationMask;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.composition.WorkspaceClusterProfile;
import tech.qiantong.qknow.hermes.cognitive.control.CacheInvariantPrefixSpec;
import tech.qiantong.qknow.hermes.cognitive.control.CoupledBudgetSyncDecision;
import tech.qiantong.qknow.hermes.cognitive.control.DualSystemThinkingMode;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemGate;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemReceipt;
import tech.qiantong.qknow.hermes.cognitive.control.PrefixInvariantBudgetCoordinator;
import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 16.1 (PIM-BSC) 契约单测：验证超阈值单根前缀、真实 BPE 门槛、簇下沉与 Effort-Cap 原子同步。
 */
class Phase16_1PrefixInvariantBudgetSyncContractTest {

    private static final List<String> CANONICAL_TOOLS = List.of(
            "search_hippocampal_graph", "read_passage_chunk", "batch_read_passages",
            "compute_table_metric", "commit_high_risk_action", "execute_verified_codeact"
    );

    @Test
    void rootSystemPromptIsBitIdenticalAcrossAllFourClustersAndExceeds1024Threshold() {
        PrefixInvariantBudgetCoordinator coordinator = new PrefixInvariantBudgetCoordinator();
        ManifoldConditionedWorkspaceCompiler mcwc = new ManifoldConditionedWorkspaceCompiler();

        List<CompiledWorkspacePlan> plans = List.of(
                mcwc.compile("r-mh", "Who is the founder of the second entity?", null, false, false, 10, 3),
                mcwc.compile("r-tm", "How many days ago did the event happen?", null, false, true, 12, 2),
                mcwc.compile("r-tb", "Compute the total average ratio from table", null, true, false, 1, 1),
                mcwc.compile("r-df", "What is the capital of X?", null, false, false, 2, 1)
        );

        Set<String> shas = new HashSet<>();
        Set<String> rootPrompts = new HashSet<>();
        Set<String> userHints = new HashSet<>();
        for (CompiledWorkspacePlan plan : plans) {
            CacheInvariantPrefixSpec spec = coordinator.compileSuperThresholdUnifiedPrefix(plan, CANONICAL_TOOLS);
            shas.add(spec.rootPromptSha256());
            rootPrompts.add(spec.unifiedRootSystemPrompt());
            userHints.add(spec.userPreambleClusterHint());

            assertTrue(spec.meetsProviderCacheThreshold(), "联合 tools Schema 必须跨过 1024 隐式缓存门槛");
            assertTrue(spec.conservativeBpeTokensWithTools() >= PrefixInvariantBudgetCoordinator.TARGET_SAFE_PREFIX_TOKENS);
            assertFalse(spec.unifiedRootSystemPrompt().contains("===="), "严禁使用无意义重复 '=' 伪填充");
            assertFalse(spec.unifiedRootSystemPrompt().contains("[Cluster:"), "分簇微指令不得拼回 SystemMessage");
            assertTrue(spec.unifiedRootSystemPrompt().contains("1-2 targeted tool calls"), "前缀必须包含每轮工具节流纪律");
            assertTrue(spec.unifiedRootSystemPrompt().contains("NEVER include parenthetical notes"), "前缀必须包含 Final Answer 零括号污染禁令");
            assertTrue(spec.unifiedRootSystemPrompt().contains("non-substitutable compound concepts"), "前缀必须包含复合概念防替代拒识条款");
            assertTrue(spec.unifiedRootSystemPrompt().contains("Washington, D.C."), "前缀必须明确保护标准缩写句点");
            assertTrue(spec.userPreambleClusterHint().length() <= PrefixInvariantBudgetCoordinator.MAX_USER_CLUSTER_HINT_CHARS);
            if (plan.cluster() == WorkspaceClusterProfile.TABULAR_QUANTITATIVE) {
                assertFalse(spec.userPreambleClusterHint().contains("Entity, XX.XX%"), "表格微提示不得强推未请求的百分比后缀");
            }
            assertEquals(CANONICAL_TOOLS, spec.canonicalToolOrder());
        }
        assertTrue(PrefixInvariantBudgetCoordinator.LOW_MIN_COMPLETION_CAP > 512
                && PrefixInvariantBudgetCoordinator.LOW_MIN_COMPLETION_CAP <= 768);
        assertTrue(PrefixInvariantBudgetCoordinator.MEDIUM_MIN_COMPLETION_CAP <= 1280);

        assertEquals(1, shas.size(), "跨全 4 簇必须产出唯一同一 SystemMessage SHA-256");
        assertEquals(1, rootPrompts.size(), "跨全 4 簇 SystemMessage 文本必须 100% 字节恒等");
        assertEquals(4, userHints.size(), "各簇下沉至 UserMessage 首段的紧凑聚焦提示应保持区分");
    }

    @Test
    void conservativeBpeEstimatorCollapsesRepeatedPaddingCharacters() {
        int plain = PrefixInvariantBudgetCoordinator.estimateConservativeBpeTokens("Hello world reasoning agent.");
        int padded = PrefixInvariantBudgetCoordinator.estimateConservativeBpeTokens("Hello world reasoning agent. " + "=".repeat(1200));
        assertTrue(padded - plain <= 5, "连续重复 '=' 不得被估算为大量有效 BPE tokens");
    }

    @Test
    void smcaFloorEscalationSynchronizesGateToSystem2AndEliminatesLowCap512Truncation() {
        PrefixInvariantBudgetCoordinator coordinator = new PrefixInvariantBudgetCoordinator();
        MonotonicDualSystemGate gate = new MonotonicDualSystemGate();
        SafeMonotonicCompositionArbiter smca = new SafeMonotonicCompositionArbiter();
        String reqId = "req-cap-sync-01";
        ModuleActivationMask mask = new ManifoldConditionedWorkspaceCompiler()
                .compile(reqId, "Compute ratio from table", null, false, false, 1, 1)
                .activationMask();

        MonotonicDualSystemReceipt rawNone512 = new MonotonicDualSystemReceipt(
                reqId, 0,
                DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                DualSystemThinkingMode.SYSTEM1_FAST_NONE,
                0.15, 0.25, false, "STAY_S1_FAST_NONE",
                DeepSeekReasoningEffort.NONE, 512, true, null, System.currentTimeMillis()
        );

        CoupledBudgetSyncDecision synced = coordinator.arbitrateEffortWithAtomicCapSync(
                reqId, 0, gate, rawNone512, mask, smca, true
        );

        assertEquals(DeepSeekReasoningEffort.LOW, synced.effectiveEffort());
        assertEquals(DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK, synced.modeAfter());
        assertEquals(DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK, gate.getCurrentMode(reqId),
                "SMCA 升档时必须同步推进 MonotonicDualSystemGate 至 SYSTEM2");
        assertTrue(synced.boundMaxCompletionTokensCap() >= PrefixInvariantBudgetCoordinator.LOW_MIN_COMPLETION_CAP,
                "LOW 档位必须原子绑定 >= LOW_MIN_COMPLETION_CAP (768) 上限，彻底消除 LOW + cap=512 截断灾难");
        assertTrue(synced.smcaFloorApplied());
        assertTrue(synced.gateStateSynchronized());
    }

    @Test
    void bindsMinimumCompletionCapsForMediumHighAndPreservesToolsOnFinalize() {
        PrefixInvariantBudgetCoordinator coordinator = new PrefixInvariantBudgetCoordinator();
        MonotonicDualSystemGate gate = new MonotonicDualSystemGate();
        SafeMonotonicCompositionArbiter smca = new SafeMonotonicCompositionArbiter();
        ModuleActivationMask mask = new ManifoldConditionedWorkspaceCompiler()
                .compile("req-mh", "Who is the founder of the second entity?", null, true, false, 10, 3)
                .activationMask();

        MonotonicDualSystemReceipt rawMed = new MonotonicDualSystemReceipt(
                "req-mh", 1,
                DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                0.70, 0.25, false, "LOCKED_SYSTEM2_ABSORBING",
                DeepSeekReasoningEffort.MEDIUM, 700, true, null, System.currentTimeMillis()
        );
        var decMed = coordinator.arbitrateEffortWithAtomicCapSync("req-mh", 1, gate, rawMed, mask, smca, true);
        assertEquals(PrefixInvariantBudgetCoordinator.MEDIUM_MIN_COMPLETION_CAP, decMed.boundMaxCompletionTokensCap());

        MonotonicDualSystemReceipt rawHigh = new MonotonicDualSystemReceipt(
                "req-mh", 2,
                DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK,
                0.90, 0.25, false, "LOCKED_SYSTEM2_ABSORBING",
                DeepSeekReasoningEffort.HIGH, 1024, true, null, System.currentTimeMillis()
        );
        var decHigh = coordinator.arbitrateEffortWithAtomicCapSync("req-mh", 2, gate, rawHigh, mask, smca, true);
        assertEquals(PrefixInvariantBudgetCoordinator.HIGH_MIN_COMPLETION_CAP, decHigh.boundMaxCompletionTokensCap());

        var fin = coordinator.resolveFinalizationDecision("req-mh", 3, gate, true);
        assertTrue(fin.preserveToolsSchemaOnFinalize(), "终轮综合必须冻结保留 tools JSON Schema");
        assertEquals(DeepSeekReasoningEffort.LOW, fin.effectiveEffort(), "已激活 S2 的会话终轮禁止逆切 NONE");
        assertTrue(fin.boundMaxCompletionTokensCap() >= PrefixInvariantBudgetCoordinator.LOW_MIN_COMPLETION_CAP);
    }
}

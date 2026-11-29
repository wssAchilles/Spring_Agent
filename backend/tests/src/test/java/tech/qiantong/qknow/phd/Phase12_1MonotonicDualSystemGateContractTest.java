package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import tech.qiantong.qknow.ai.deepseek.DeepSeekCompatibleChatModel;
import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.benchmark.ablation.HnscdsAblationConfig;
import tech.qiantong.qknow.hermes.cognitive.control.CognitiveStepPhase;
import tech.qiantong.qknow.hermes.cognitive.control.DualSystemThinkingMode;
import tech.qiantong.qknow.hermes.cognitive.control.EpistemicDampingSignal;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemGate;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemReceipt;
import tech.qiantong.qknow.hermes.cognitive.control.MonotonicDualSystemSignal;
import tech.qiantong.qknow.hermes.cognitive.control.ReasoningEffortInjectingChatModel;
import tech.qiantong.qknow.hermes.cognitive.control.StepComputePolicy;
import tech.qiantong.qknow.hermes.cognitive.control.StepEvidenceDriftTracker;
import tech.qiantong.qknow.hermes.cognitive.control.StepManifoldDifficultySignal;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;
import tech.qiantong.qknow.hermes.cognitive.supernet.DeepSeekReasoningEffort;
import tech.qiantong.qknow.hermes.cognitive.supernet.HypersphericalSupernetRouter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 12.1 (M-DSG) 不可逆单调双系统思考门控与百炼多轮升档协议契约单测。
 */
class Phase12_1MonotonicDualSystemGateContractTest {

    @Test
    void fastSystemReleasesNoneOnSimpleRetrievalAndEscalatesMonotonicallyWithoutReversion() {
        StepComputePolicy policy = new StepComputePolicy();
        policy.calibrateFromDefaultMultiHopPrior();
        MonotonicDualSystemGate gate = new MonotonicDualSystemGate();

        float[] qVec = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Who directed the film?", 1024);
        float[] e1 = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Film article paragraph one", 1024);
        float[] e2 = LocalitySensitiveFeatureHasher.projectToUnitSphereFloat("Film article paragraph two", 1024);

        // Turn 0 & Step 1：简单只读检索、高边际无冲突，定理 1 期权边界应抑制过度锁定，允许连续释放 NONE
        StepManifoldDifficultySignal readSignal = new StepManifoldDifficultySignal(
                CognitiveStepPhase.EXPLORE_RETRIEVE, List.of(e1, e2), 0.05, 0.10, 1, 0,
                false, 0.35, DeepSeekReasoningEffort.NONE, false
        );
        EpistemicDampingSignal damp0 = new EpistemicDampingSignal(readSignal, 0.80, 0, 0L, 6000L, true);
        MonotonicDualSystemReceipt r0 = gate.decideStep(
                "req-mdsg-1", 0, qVec,
                new MonotonicDualSystemSignal(damp0, 0.10, false, 0, 2, true, 0.32),
                List.of(), policy
        );
        assertEquals(DualSystemThinkingMode.SYSTEM1_FAST_NONE, r0.modeAfter());
        assertEquals(DeepSeekReasoningEffort.NONE, r0.chosenEffort());
        assertEquals(512, r0.recommendedMaxCompletionTokens());
        assertFalse(r0.irreversibleEscalationTriggered());
        assertTrue(r0.continuationOptionThresholdTheta() > MonotonicDualSystemSignal.DEFAULT_STEP_THINK_COST_C,
                "第 0 步尚余快步时，期权阈值 theta_0 应严格大于单步边际代价 c_t 以保护快通行通道");

        MonotonicDualSystemReceipt r1 = gate.decideStep(
                "req-mdsg-1", 1, qVec,
                new MonotonicDualSystemSignal(damp0, 0.12, false, 1, 2, true, 0.30),
                List.of(e1), policy
        );
        assertEquals(DeepSeekReasoningEffort.NONE, r1.chosenEffort());
        assertEquals(DualSystemThinkingMode.SYSTEM1_FAST_NONE, r1.modeAfter());

        // Step 2：触发 ESCF 竞争冲突/进入综合，立即不可逆升档至 SYSTEM2_DELIBERATE_THINK
        StepManifoldDifficultySignal verifySignal = new StepManifoldDifficultySignal(
                CognitiveStepPhase.VERIFY_SYNTHESIZE, List.of(e1, e2), 0.25, 0.35, 3, 0,
                true, 0.04, DeepSeekReasoningEffort.LOW, false
        );
        EpistemicDampingSignal damp2 = new EpistemicDampingSignal(verifySignal, 0.40, 0, 300L, 6000L, false);
        MonotonicDualSystemReceipt r2 = gate.decideStep(
                "req-mdsg-1", 2, qVec,
                new MonotonicDualSystemSignal(damp2, 0.60, true, 2, 2, false, 0.04),
                List.of(e1, e2), policy
        );
        assertEquals(DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK, r2.modeAfter());
        assertTrue(r2.irreversibleEscalationTriggered());
        assertTrue(r2.chosenEffort().thinkingEnabled(), "升档后必须分配 LOW/MEDIUM/HIGH");

        // Step 3：即使重新喂入低难度纯检索信号，不可逆吸收律严禁退回 NONE
        MonotonicDualSystemReceipt r3 = gate.decideStep(
                "req-mdsg-1", 3, qVec,
                new MonotonicDualSystemSignal(damp0, 0.05, false, 2, 2, true, 0.45),
                List.of(e1, e2), policy
        );
        assertEquals(DualSystemThinkingMode.SYSTEM2_DELIBERATE_THINK, r3.modeAfter());
        assertTrue(r3.chosenEffort().thinkingEnabled(), "一旦激活思考链绝不允许反向回退至 NONE");
        assertEquals(1, gate.getEscalationCount("req-mdsg-1"), "全会话不可逆升档至多发生 1 次");
        assertEquals(0L, gate.getTelemetryStats().get("monotonicityViolations"));
    }

    @Test
    void driftTrackerIsolatesBypassSupernetAndHonorsDualSystemEscalation() {
        StepComputePolicy policy = new StepComputePolicy();
        policy.calibrateFromDefaultMultiHopPrior();
        MonotonicDualSystemGate gate = new MonotonicDualSystemGate();
        StepEvidenceDriftTracker tracker = new StepEvidenceDriftTracker(
                new HypersphericalSupernetRouter("test-router", 42L),
                new UnitSphereEmbeddingResolver()
        );
        HnscdsAblationConfig g23 = HnscdsAblationConfig.g23V7MonotonicDualSystem(42L);

        StepManifoldDifficultySignal s1Manifold = new StepManifoldDifficultySignal(
                CognitiveStepPhase.EXPLORE_RETRIEVE, List.of(), 0.0, 0.10, 1, 0,
                false, 0.35, DeepSeekReasoningEffort.NONE, false
        );
        MonotonicDualSystemReceipt step1 = tracker.observeStepWithMonotonicDualSystem(
                "req-tracker-mdsg", "Where is it located?", "search_hippocampal_graph", "Retrieved passage title X",
                new MonotonicDualSystemSignal(
                        new EpistemicDampingSignal(s1Manifold, 0.60, 0, 0L, 6000L, true),
                        0.10, false, 0, 2, true, 0.35
                ),
                gate, policy, g23
        );
        assertEquals(DeepSeekReasoningEffort.NONE, step1.chosenEffort(),
                "即使 g23 开启 driftReplanEnabled，旁路超网绝不得提前污染 state.thinkingActivated 阻断首步 NONE");

        StepManifoldDifficultySignal codeActManifold = new StepManifoldDifficultySignal(
                CognitiveStepPhase.CODEACT_PROGRAM, List.of(), 0.30, 0.45, 2, 0,
                false, 0.15, DeepSeekReasoningEffort.LOW, false
        );
        MonotonicDualSystemReceipt step2 = tracker.observeStepWithMonotonicDualSystem(
                "req-tracker-mdsg", "Where is it located?", "execute_verified_codeact", "Computed table sum",
                new MonotonicDualSystemSignal(
                        new EpistemicDampingSignal(codeActManifold, 0.50, 0, 120L, 6000L, false),
                        0.45, false, 1, 2, false, 0.15
                ),
                gate, policy, g23
        );
        assertTrue(step2.chosenEffort().thinkingEnabled());
        assertTrue(step2.irreversibleEscalationTriggered());
        assertEquals(2, tracker.getDualSystemReceipts("req-tracker-mdsg").size());
    }

    @Test
    void noneThenLowMonotonicTransitionProducesProtocolSafeBailianRequestBodies() {
        DeepSeekCompatibleChatModel bailianModel = new DeepSeekCompatibleChatModel(
                "https://dashscope.aliyuncs.com/compatible-mode", "sk-test", "deepseek-v4.1-flash", 0.2, 4096);
        AtomicReference<Map<String, Object>> capturedBody = new AtomicReference<>();
        AtomicReference<ReasoningEffortInjectingChatModel.StepEffortDirective> directiveRef = new AtomicReference<>(
                new ReasoningEffortInjectingChatModel.StepEffortDirective(DeepSeekReasoningEffort.NONE, 512)
        );
        ChatModel spyDelegate = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                capturedBody.set(bailianModel.buildRequestBody(prompt, false));
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }

            @Override
            public ChatOptions getDefaultOptions() {
                return null;
            }
        };
        ReasoningEffortInjectingChatModel wrapper = ReasoningEffortInjectingChatModel.withDirectiveSupplier(
                spyDelegate, directiveRef::get, null
        );

        // 第 1 轮 NONE 模式：enable_thinking=false，无 reasoning_effort
        wrapper.call(new Prompt(List.of(new UserMessage("Search entity A"))));
        Map<String, Object> bodyNone = capturedBody.get();
        assertEquals(Boolean.FALSE, bodyNone.get("enable_thinking"));
        assertFalse(bodyNone.containsKey("reasoning_effort"));
        assertEquals(512, bodyNone.get("max_completion_tokens"));

        // 第 2 轮升档至 LOW：附带第 1 轮不含 reasoning_content 的 assistant(tool_calls)，验证自动补齐 ""
        AssistantMessage prevAssistantToolCall = AssistantMessage.builder()
                .content("")
                .properties(Map.of(
                        "tool_calls", List.of(Map.of("id", "call_1", "type", "function",
                                "function", Map.of("name", "search_hippocampal_graph", "arguments", "{\"query\":\"A\"}")))
                ))
                .build();
        Message toolResp = new Message() {
            @Override public String getText() { return "Passage A content"; }
            @Override public MessageType getMessageType() { return MessageType.TOOL; }
            @Override public Map<String, Object> getMetadata() { return Map.of("tool_call_id", "call_1"); }
        };

        directiveRef.set(new ReasoningEffortInjectingChatModel.StepEffortDirective(DeepSeekReasoningEffort.LOW, 1024));
        wrapper.call(new Prompt(List.of(new UserMessage("Search entity A"), prevAssistantToolCall, toolResp)));
        Map<String, Object> bodyLow = capturedBody.get();
        assertEquals(Boolean.TRUE, bodyLow.get("enable_thinking"));
        assertEquals("low", bodyLow.get("reasoning_effort"));
        assertEquals(1024, bodyLow.get("max_completion_tokens"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> msgs = (List<Map<String, Object>>) bodyLow.get("messages");
        assertEquals("", msgs.get(1).get("reasoning_content"),
                "NONE -> LOW 升档时必须自动为前序 tool_calls 消息补入空串 reasoning_content 以确保 HTTP 200 零冲突");
    }
}

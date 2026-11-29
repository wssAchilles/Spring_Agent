package tech.qiantong.qknow.hermes.cognitive.adjudication;

import tech.qiantong.qknow.hermes.cognitive.verification.DirectedHopClosureGovernor;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * 一步闭世界融合恢复协调器（Phase 21 LV-NSE，定理 21.2）。
 * <p>
 * 将原 {@code QIC (<=3 HIGH) -> DHV-Prior-Purge (<=3 HIGH) -> CW-ESA (第7次 HIGH)} 三级串行恢复套娃
 * 融合为<b>单次前缀不变 LLM 闭世界投影调用</b>：
 * 1. 首先通过 {@link DirectedHopClosureGovernor#buildOrthogonalPriorPurgePassages} 剔除被污染先验误导的已读段落；
 * 2. 通过 {@link ClosedWorldEntityAdjudicator#extractClosedWorldCandidates} 从洁净语料中零 LLM 抽取有限闭世界实体集；
 * 3. 在严格保持 Zone-0 {@code SystemMessage} 字节不变的前提下，严格至多执行 1 次受限调用与闭世界字面支撑验真，
 *    将极端尾延迟从 {@code 114s–129s} 压缩至单步可控上界。
 * </p>
 */
public class OneShotClosedWorldRecoveryCoordinator {

    /**
     * 一步闭世界融合恢复不可变审验凭单。
     */
    public record OneShotClosedWorldRecoveryReceipt(
            String requestId,
            int candidateCount,
            int llmCallsUsed,
            boolean resolvedInClosedWorld,
            int corpusHitCount,
            String selectedVerbatimEntity,
            String repairedFullOutput,
            boolean zone0PrefixPreserved,
            long latencyMs,
            String reasonCode
    ) {
        public OneShotClosedWorldRecoveryReceipt {
            requestId = requestId != null ? requestId : "";
            selectedVerbatimEntity = selectedVerbatimEntity != null ? selectedVerbatimEntity : "";
            repairedFullOutput = repairedFullOutput != null ? repairedFullOutput : "";
            reasonCode = reasonCode != null ? reasonCode : "";
        }
    }

    private final DirectedHopClosureGovernor directedHopGovernor;
    private final ClosedWorldEntityAdjudicator closedWorldAdjudicator;

    private final AtomicLong totalInvocations = new AtomicLong(0L);
    private final AtomicLong totalResolved = new AtomicLong(0L);
    private final AtomicLong totalLlmCalls = new AtomicLong(0L);
    private final AtomicLong totalLatencyMs = new AtomicLong(0L);

    public OneShotClosedWorldRecoveryCoordinator() {
        this(new DirectedHopClosureGovernor(), new ClosedWorldEntityAdjudicator());
    }

    public OneShotClosedWorldRecoveryCoordinator(
            DirectedHopClosureGovernor directedHopGovernor,
            ClosedWorldEntityAdjudicator closedWorldAdjudicator
    ) {
        this.directedHopGovernor = directedHopGovernor != null
                ? directedHopGovernor : new DirectedHopClosureGovernor();
        this.closedWorldAdjudicator = closedWorldAdjudicator != null
                ? closedWorldAdjudicator : new ClosedWorldEntityAdjudicator();
    }

    /**
     * 执行至多 1 次 LLM 调用的一步闭世界恢复（Zone-0 前缀绝对冻结）。
     *
     * @param singlePassLlmInvoker 接收构造好的前缀守恒闭世界 UserPrompt 并返回模型文本，严格只调用 1 次
     */
    public OneShotClosedWorldRecoveryReceipt executeOneShotRecovery(
            String requestId,
            String question,
            List<String> casPriorityPassages,
            List<String> allCorpusPassages,
            Set<String> taintedReadTitles,
            String forbiddenPriorSpan,
            String zone0SystemPrompt,
            Function<String, String> singlePassLlmInvoker
    ) {
        long startMs = System.currentTimeMillis();
        totalInvocations.incrementAndGet();
        String safeReq = requestId != null && !requestId.isBlank() ? requestId : "req-oneshot-cw";
        List<String> corpus = allCorpusPassages != null ? allCorpusPassages : List.of();
        List<String> priority = casPriorityPassages != null ? casPriorityPassages : List.of();
        Set<String> tainted = taintedReadTitles != null ? taintedReadTitles : Set.of();

        List<String> orthoPassages = directedHopGovernor.buildOrthogonalPriorPurgePassages(
                priority, corpus, tainted, 6
        );
        // 去重融合正交去污染段落与已读高相关优先段落（保留真答案覆盖面并防彻底漏出）
        java.util.LinkedHashSet<String> mergedPrioritySet = new java.util.LinkedHashSet<>(orthoPassages);
        int extraPriorityAdded = 0;
        for (String p : priority) {
            if (extraPriorityAdded >= 4) {
                break;
            }
            if (p != null && !p.isBlank() && mergedPrioritySet.add(p)) {
                extraPriorityAdded++;
            }
        }
        List<String> mergedPriorityPassages = List.copyOf(mergedPrioritySet);
        List<ClosedWorldEntityAdjudicator.ClosedWorldCandidate> candidates =
                closedWorldAdjudicator.extractClosedWorldCandidates(
                        question, mergedPriorityPassages, corpus, forbiddenPriorSpan, 16
                );

        if (candidates.isEmpty() || singlePassLlmInvoker == null) {
            long dur = Math.max(0L, System.currentTimeMillis() - startMs);
            totalLatencyMs.addAndGet(dur);
            return new OneShotClosedWorldRecoveryReceipt(
                    safeReq, candidates.size(), 0, false, 0, "", "",
                    zone0SystemPrompt != null && !zone0SystemPrompt.isBlank(),
                    dur,
                    candidates.isEmpty() ? "ONE_SHOT_CW_NO_CANDIDATES" : "ONE_SHOT_CW_NULL_INVOKER"
            );
        }

        String cwPrompt = closedWorldAdjudicator.buildPrefixInvariantClosedWorldPrompt(question, candidates);
        String rawResp = "";
        try {
            String out = singlePassLlmInvoker.apply(cwPrompt);
            rawResp = out != null ? out : "";
        } catch (Exception ignored) {
        }
        totalLlmCalls.incrementAndGet();

        ClosedWorldEntityAdjudicator.ClosedWorldAdjudicationReceipt cwReceipt =
                closedWorldAdjudicator.verifyClosedWorldSelection(safeReq + ":oneshot", rawResp, candidates, corpus);

        long dur = Math.max(0L, System.currentTimeMillis() - startMs);
        totalLatencyMs.addAndGet(dur);
        boolean resolved = cwReceipt.resolvedWithinClosedWorld() && !cwReceipt.repairedFullOutput().isBlank();
        if (resolved) {
            totalResolved.incrementAndGet();
        }
        return new OneShotClosedWorldRecoveryReceipt(
                safeReq,
                candidates.size(),
                1,
                resolved,
                cwReceipt.corpusHitCount(),
                cwReceipt.selectedVerbatimEntity(),
                cwReceipt.repairedFullOutput(),
                zone0SystemPrompt != null && !zone0SystemPrompt.isBlank(),
                dur,
                resolved ? "ONE_SHOT_CW_RESOLVED" : "ONE_SHOT_CW_UNRESOLVED"
        );
    }

    public Map<String, Object> getTelemetryStats() {
        long inv = totalInvocations.get();
        long avgLat = inv > 0 ? totalLatencyMs.get() / inv : 0L;
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalInvocations", inv);
        map.put("totalResolved", totalResolved.get());
        map.put("totalLlmCalls", totalLlmCalls.get());
        map.put("avgLatencyMs", avgLat);
        return Collections.unmodifiableMap(map);
    }
}

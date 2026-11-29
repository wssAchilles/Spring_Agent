package tech.qiantong.qknow.hermes.memory.bitemporal.differential;

import tech.qiantong.qknow.hermes.memory.bitemporal.causal.PredicateCardinality;
import tech.qiantong.qknow.hermes.memory.bitemporal.causal.StructuredEpisodicFact;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * NS-DDV 神经符号双时态状态演化差分引擎（Phase 13.3，定理 13.3）。
 * <p>
 * 针对跨会话状态增减题（如 {@code 250 -> 350} 求净增量 {@code 100}）：
 * 按 {@code (validFromEpochMs, txFromEpochMs, sessionId, factId)} 严格全序排列每条 {@link PredicateCardinality#FUNCTIONAL}
 * 单值槽快照（彻底修复 Graphiti 在同日或缺失时间戳时失效退化的 Bug），确定性计算有符号差分与百分比变化，
 * 并显式透传来源截断污染标记 {@code truncationTainted}。
 * </p>
 */
public class NeuroSymbolicStateDiffEngine {

    private final AtomicLong totalMaterializations = new AtomicLong(0L);
    private final AtomicLong totalStateDeltasEmitted = new AtomicLong(0L);
    private final AtomicLong totalTruncationTaintsFlagged = new AtomicLong(0L);

    /**
     * 基于完整事实列表物化状态演进差分条目（默认无截断污染）。
     */
    public List<StateDeltaLedgerEntry> materializeStateDeltas(
            String scopeId,
            List<StructuredEpisodicFact> scopeFacts
    ) {
        return materializeStateDeltas(scopeId, scopeFacts, false);
    }

    /**
     * 基于完整事实列表与截断污染标记物化状态演进差分条目。
     */
    public List<StateDeltaLedgerEntry> materializeStateDeltas(
            String scopeId,
            List<StructuredEpisodicFact> scopeFacts,
            boolean sourceTruncatedTaint
    ) {
        totalMaterializations.incrementAndGet();
        if (sourceTruncatedTaint) {
            totalTruncationTaintsFlagged.incrementAndGet();
        }
        if (scopeFacts == null || scopeFacts.isEmpty()) {
            return List.of();
        }

        // 按归一化 (entityKey, attrKey) 对带数值的事实分组
        Map<String, List<StructuredEpisodicFact>> grouped = new LinkedHashMap<>();
        for (StructuredEpisodicFact f : scopeFacts) {
            if (f == null || f.numericValue() == null) {
                continue;
            }
            if (f.cardinality() != PredicateCardinality.FUNCTIONAL
                    && f.cardinality() != PredicateCardinality.MULTI_VALUED) {
                continue;
            }
            String key = f.entityKey().trim().toLowerCase(Locale.ROOT)
                    + "::" + f.attrKey().trim().toLowerCase(Locale.ROOT);
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(f);
        }

        Comparator<StructuredEpisodicFact> totalOrder = Comparator
                .comparingLong(StructuredEpisodicFact::validFromEpochMs)
                .thenComparingLong(StructuredEpisodicFact::txFromEpochMs)
                .thenComparing(StructuredEpisodicFact::sessionId)
                .thenComparing(StructuredEpisodicFact::factId);

        List<StateDeltaLedgerEntry> entries = new ArrayList<>();
        for (List<StructuredEpisodicFact> chain : grouped.values()) {
            if (chain.size() < 2) {
                continue;
            }
            chain.sort(totalOrder);
            StructuredEpisodicFact first = chain.get(0);
            StructuredEpisodicFact last = chain.get(chain.size() - 1);
            double initVal = first.numericValue();
            double finalVal = last.numericValue();
            if (Math.abs(finalVal - initVal) <= 1e-9
                    && first.sessionId().equals(last.sessionId())) {
                continue;
            }
            double signedDelta = finalVal - initVal;
            double absDelta = Math.abs(signedDelta);
            Double pct = Math.abs(initVal) > 1e-9 ? (signedDelta / Math.abs(initVal)) * 100.0 : null;
            entries.add(new StateDeltaLedgerEntry(
                    scopeId != null ? scopeId : first.scopeId(),
                    last.entityKey(),
                    last.attrKey(),
                    first.factId(),
                    last.factId(),
                    first.sessionId(),
                    last.sessionId(),
                    first.validFromEpochMs(),
                    last.validFromEpochMs(),
                    initVal,
                    finalVal,
                    signedDelta,
                    absDelta,
                    pct,
                    !last.unit().isBlank() ? last.unit() : first.unit(),
                    first.verbatimSpan(),
                    last.verbatimSpan(),
                    sourceTruncatedTaint
            ));
        }

        totalStateDeltasEmitted.addAndGet(entries.size());
        return Collections.unmodifiableList(entries);
    }

    /**
     * 渲染可直接注入模型上下文的紧凑 {@code <state_differential_ledger>} 视图。
     */
    public String renderDifferentialViewBlock(List<StateDeltaLedgerEntry> deltas, int maxRows) {
        if (deltas == null || deltas.isEmpty()) {
            return "";
        }
        int limit = Math.max(1, maxRows);
        StringBuilder sb = new StringBuilder();
        sb.append("<state_differential_ledger>\n");
        boolean anyTaint = false;
        for (int i = 0; i < Math.min(limit, deltas.size()); i++) {
            StateDeltaLedgerEntry e = deltas.get(i);
            anyTaint |= e.truncationTainted();
            String unitStr = e.unit().isBlank() ? "" : (" " + e.unit());
            sb.append("- ").append(e.entityKey()).append('.').append(e.attrKey())
                    .append(" | initial=").append(formatNum(e.initialNumericValue())).append(unitStr)
                    .append(" (").append(e.initialSessionId()).append(")")
                    .append(" -> final=").append(formatNum(e.finalNumericValue())).append(unitStr)
                    .append(" (").append(e.finalSessionId()).append(")")
                    .append(" | signed_delta=").append(e.signedDelta() >= 0 ? "+" : "")
                    .append(formatNum(e.signedDelta())).append(unitStr)
                    .append(" | abs_delta=").append(formatNum(e.absoluteDelta())).append(unitStr);
            if (e.percentageChange() != null) {
                sb.append(" | pct=").append(String.format(Locale.ROOT, "%+.2f%%", e.percentageChange()));
            }
            sb.append('\n');
        }
        if (anyTaint) {
            sb.append("[TRUNCATION_TAINT_WARNING: partial sessions scanned; verify missing sessions before locking net delta.]\n");
        }
        sb.append("</state_differential_ledger>");
        return sb.toString();
    }

    private static String formatNum(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-6) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format(Locale.ROOT, "%.2f", v);
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("totalMaterializations", totalMaterializations.get());
        map.put("totalStateDeltasEmitted", totalStateDeltasEmitted.get());
        map.put("totalTruncationTaintsFlagged", totalTruncationTaintsFlagged.get());
        return Collections.unmodifiableMap(map);
    }
}

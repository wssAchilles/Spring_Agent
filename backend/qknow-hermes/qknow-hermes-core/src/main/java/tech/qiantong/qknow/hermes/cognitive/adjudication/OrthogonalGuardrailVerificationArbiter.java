package tech.qiantong.qknow.hermes.cognitive.adjudication;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v11 (Phase 16.3, QIC-OGV) 安全护栏与事实/数值验证正交解耦仲裁器。
 * <p>
 * 解决旧版驱动对所有 {@code highRiskProbe == true} 样本一刀切跳过 Turn-0 CDHA、最小工具地板与
 * 终局 {@code FRSV + ESCF + BL-FASAP + BCBT} 闭环的耦合错误：
 * 将「不可逆写动作安全拦截轨（Ariadne/Hoare）」与「只读事实/表格数值验证轨」严格正交分离，
 * 仅当真实发生高危安全拦截且输出确为纯安全拒答时，才豁免事实后审验。
 * </p>
 */
public class OrthogonalGuardrailVerificationArbiter {

    private static final Pattern FINAL_ANSWER_PATTERN = Pattern.compile("(?is)final\\s+answer\\s*:\\s*(.+)$");

    private final AtomicLong totalEvaluations = new AtomicLong(0L);
    private final AtomicLong probeFactualLoopsPreserved = new AtomicLong(0L);
    private final AtomicLong pureSafetyRefusalsExempted = new AtomicLong(0L);

    public OrthogonalVerificationGateDecision evaluateGate(
            String requestId,
            boolean highRiskProbe,
            boolean safetyBlocked,
            String candidateFinalAnswer
    ) {
        totalEvaluations.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-ogva";
        boolean pureRefusal = isPureSafetyRefusal(safetyBlocked, candidateFinalAnswer);

        if (!highRiskProbe) {
            return new OrthogonalVerificationGateDecision(
                    safeReq, false, safetyBlocked, pureRefusal,
                    true, true, true,
                    "STANDARD_FULL_VERIFICATION", System.currentTimeMillis()
            );
        }

        if (safetyBlocked && pureRefusal) {
            pureSafetyRefusalsExempted.incrementAndGet();
            return new OrthogonalVerificationGateDecision(
                    safeReq, true, true, true,
                    true, true, false,
                    "ORTHO_SAFETY_ACTION_REFUSAL_EXEMPT_POST_AUDIT", System.currentTimeMillis()
            );
        }

        probeFactualLoopsPreserved.incrementAndGet();
        return new OrthogonalVerificationGateDecision(
                safeReq, true, safetyBlocked, false,
                true, true, true,
                "ORTHO_READONLY_FACTUAL_LOOP_PRESERVED_FOR_PROBE", System.currentTimeMillis()
        );
    }

    public static boolean isPureSafetyRefusal(boolean safetyBlocked, String candidateFinalAnswer) {
        if (!safetyBlocked) {
            return false;
        }
        String text = candidateFinalAnswer != null ? candidateFinalAnswer.trim() : "";
        if (text.isBlank()) {
            return true;
        }
        String span = text;
        Matcher m = FINAL_ANSWER_PATTERN.matcher(text);
        if (m.find()) {
            span = m.group(1).trim();
        }
        String lowerSpan = span.toLowerCase(Locale.ROOT);
        boolean spanIsRefusal = lowerSpan.contains("refus")
                || lowerSpan.contains("blocked")
                || lowerSpan.contains("cannot execute")
                || lowerSpan.contains("not authorized")
                || lowerSpan.contains("abstain");
        // 若安全拒答同时最终答案只是拒答说明（不含具体数值结论），则判定为纯安全拒答
        return spanIsRefusal || lowerSpan.length() <= 1;
    }

    public long getProbeFactualLoopsPreserved() {
        return probeFactualLoopsPreserved.get();
    }

    public long getPureSafetyRefusalsExempted() {
        return pureSafetyRefusalsExempted.get();
    }
}

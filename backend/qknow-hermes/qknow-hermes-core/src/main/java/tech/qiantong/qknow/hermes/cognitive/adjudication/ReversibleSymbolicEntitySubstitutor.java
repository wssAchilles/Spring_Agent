package tech.qiantong.qknow.hermes.cognitive.adjudication;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v10 (Phase 15.2, RSES-CDHA) 可逆符号置换反事实解耦引擎。
 * <p>
 * 依据定理 15.2（Basmov et al. 2025 &amp; Xie et al. ICLR 2024），当多跳推理出现高冲突或封闭语料 0 命中参数先验劫持时，
 * 纯自然语言禁令无法压制 Transformer FFN 的参数记忆惯性。本引擎在局部 BCBT 恢复分支构造严格可逆双射
 * {@code pi: E <-> {__ENT_01__, ..., __ENT_m__}}（按文档规范首次出现序确定性编号，单趟长度降序词边界匹配），
 * 切断 FFN 世界知识共振后，再以线性时间确定性逆映射还原并核验封闭语料接地完整性。
 * </p>
 */
public class ReversibleSymbolicEntitySubstitutor {

    private static final Pattern PROPER_NOUN_SPAN_PATTERN = Pattern.compile(
            "\\b(?:[A-Z][a-zA-Z'\\-]{1,}(?:\\s+(?:of|the|for|and|in|on|at|de|la|du|[A-Z][a-zA-Z'\\-\\.]*)){1,5})\\b"
                    + "|\\b[A-Z]{2,5}\\b"
    );
    private static final Pattern SYMBOL_TOKEN_PATTERN = Pattern.compile("__ENT_(\\d{2,})__");
    private static final Pattern FINAL_ANSWER_PATTERN = Pattern.compile("(?is)final\\s+answer\\s*:\\s*(.+)$");
    private static final Set<String> EXEMPT_PROPER_PHRASES = Set.of(
            "final answer", "united states", "united kingdom", "new york", "january", "february",
            "march", "april", "may", "june", "july", "august", "september", "october", "november", "december",
            "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
            "the", "this", "that", "these", "those", "which", "where", "when", "who", "what",
            "cdha", "bcbt", "frsv", "escf", "json", "python", "none", "true", "false"
    );

    private final CounterfactualDualHypothesisAdjudicator groundingChecker = new CounterfactualDualHypothesisAdjudicator();

    private final AtomicLong totalSessionsCreated = new AtomicLong(0L);
    private final AtomicLong totalEntitiesSubstituted = new AtomicLong(0L);
    private final AtomicLong roundTripInvariantViolations = new AtomicLong(0L);
    private final AtomicLong successfulDecoupledRestorations = new AtomicLong(0L);
    private final AtomicLong priorHijacksNeutralized = new AtomicLong(0L);

    /**
     * 按文档规范首次出现序构造严格可逆的双射符号映射会话。
     */
    public SymbolicSubstitutionSession createBijectionSession(
            String requestId,
            String question,
            List<String> corpusPassages,
            String forbiddenPriorSpan
    ) {
        String safeReq = requestId != null ? requestId : "req-rses";
        List<String> passages = corpusPassages != null ? corpusPassages : List.of();
        Set<String> candidates = new LinkedHashSet<>();

        if (forbiddenPriorSpan != null && !forbiddenPriorSpan.isBlank()) {
            String trimmedPrior = forbiddenPriorSpan.trim();
            if (isEligibleEntity(trimmedPrior)) {
                candidates.add(trimmedPrior);
            }
        }
        extractCandidatesFromText(question, candidates);
        for (String p : passages) {
            extractCandidatesFromText(p, candidates);
            if (candidates.size() >= 36) {
                break;
            }
        }

        // 先按出现序锁定规范编号，若文本本身已含占位符则跳过以保公理 A1
        StringBuilder joined = new StringBuilder();
        if (question != null) {
            joined.append(question).append('\n');
        }
        for (String p : passages) {
            if (p != null) {
                joined.append(p).append('\n');
            }
        }
        String allRaw = joined.toString();

        Map<String, String> e2s = new LinkedHashMap<>();
        Map<String, String> s2e = new LinkedHashMap<>();
        int index = 1;
        for (String ent : candidates) {
            String sym;
            do {
                sym = String.format(Locale.ROOT, "__ENT_%02d__", index++);
            } while (allRaw.contains(sym));
            e2s.put(ent, sym);
            s2e.put(sym, ent);
        }

        String forbiddenSym = (forbiddenPriorSpan != null)
                ? e2s.getOrDefault(forbiddenPriorSpan.trim(), "")
                : "";

        SymbolicSubstitutionSession draft = new SymbolicSubstitutionSession(
                safeReq + ":rses",
                safeReq,
                Collections.unmodifiableMap(e2s),
                Collections.unmodifiableMap(s2e),
                forbiddenSym,
                true,
                System.currentTimeMillis()
        );

        boolean verified = true;
        if (!allRaw.isEmpty() && !e2s.isEmpty()) {
            String probe = allRaw.length() > 1600 ? allRaw.substring(0, 1600) : allRaw;
            String fwd = applyForwardSubstitution(draft, probe);
            String rev = applyInverseSubstitution(draft, fwd);
            verified = probe.equals(rev);
            if (!verified) {
                roundTripInvariantViolations.incrementAndGet();
            }
        }

        SymbolicSubstitutionSession finalSession = new SymbolicSubstitutionSession(
                draft.sessionId(),
                draft.requestId(),
                draft.entityToSymbol(),
                draft.symbolToEntity(),
                draft.forbiddenPriorSymbol(),
                verified,
                draft.createdAtMs()
        );
        totalSessionsCreated.incrementAndGet();
        totalEntitiesSubstituted.addAndGet(e2s.size());
        return finalSession;
    }

    /**
     * 前向可逆置换：按实体长度降序单趟词边界替换，彻底杜绝子串重叠污染与 JSON 键破坏。
     */
    public String applyForwardSubstitution(SymbolicSubstitutionSession session, String rawText) {
        if (rawText == null || rawText.isEmpty() || session == null || session.entityToSymbol().isEmpty()) {
            return rawText != null ? rawText : "";
        }
        List<String> keysByLenDesc = new ArrayList<>(session.entityToSymbol().keySet());
        keysByLenDesc.sort(Comparator.comparingInt(String::length).reversed());

        StringBuilder regex = new StringBuilder("(?<![A-Za-z0-9_])(");
        boolean first = true;
        for (String key : keysByLenDesc) {
            if (!first) {
                regex.append('|');
            }
            regex.append(Pattern.quote(key));
            first = false;
        }
        regex.append(")(?![A-Za-z0-9_])");

        Pattern pat = Pattern.compile(regex.toString());
        Matcher m = pat.matcher(rawText);
        StringBuilder sb = new StringBuilder(rawText.length() + 64);
        while (m.find()) {
            String matched = m.group(1);
            String sym = session.entityToSymbol().get(matched);
            m.appendReplacement(sb, Matcher.quoteReplacement(sym != null ? sym : matched));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 逆向确定性还原原始自然语言实体。
     */
    public String applyInverseSubstitution(SymbolicSubstitutionSession session, String symbolicText) {
        if (symbolicText == null || symbolicText.isEmpty() || session == null || session.symbolToEntity().isEmpty()) {
            return symbolicText != null ? symbolicText : "";
        }
        Matcher m = SYMBOL_TOKEN_PATTERN.matcher(symbolicText);
        StringBuilder sb = new StringBuilder(symbolicText.length() + 64);
        while (m.find()) {
            String sym = m.group(0);
            String orig = session.symbolToEntity().get(sym);
            m.appendReplacement(sb, Matcher.quoteReplacement(orig != null ? orig : sym));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 构造仅作用于局部 BCBT 尾部恢复提示的符号化反事实解耦指令（严禁修改 Zone-0 前缀）。
     */
    public String buildSymbolicCounterfactualPrompt(
            SymbolicSubstitutionSession session,
            String question,
            List<String> corpusLeads,
            String forbiddenPriorSpan
    ) {
        String symQuestion = applyForwardSubstitution(session, question != null ? question : "");
        StringBuilder sb = new StringBuilder();
        sb.append("[RSES-CDHA Reversible Symbolic Decoupling Active]\n");
        sb.append("Real entities below are mapped to neutral symbols `__ENT_xx__` to block parametric memory bias. ");
        sb.append("Solve strictly from symbolic topology & corpus passages, and end with `Final Answer: __ENT_xx__` (or exact literal from corpus).\n");
        sb.append("Symbolic Question: ").append(symQuestion).append("\n");
        if (forbiddenPriorSpan != null && !forbiddenPriorSpan.isBlank()) {
            String symPrior = session != null && !session.forbiddenPriorSymbol().isBlank()
                    ? session.forbiddenPriorSymbol()
                    : forbiddenPriorSpan;
            sb.append("FORBIDDEN Prior Symbol/Entity (ZERO corpus hits): ").append(symPrior).append("\n");
        }
        if (corpusLeads != null && !corpusLeads.isEmpty()) {
            sb.append("Symbolic Grounded Corpus Leads:\n");
            for (int i = 0; i < Math.min(3, corpusLeads.size()); i++) {
                sb.append("  ").append(i + 1).append(". ")
                        .append(applyForwardSubstitution(session, corpusLeads.get(i))).append("\n");
            }
        }
        return sb.toString();
    }

    /**
     * 还原符号输出并执行双射闭包检验与封闭语料命中验证。
     */
    public SymbolicRestorationReceipt restoreAndVerify(
            SymbolicSubstitutionSession session,
            String symbolicAnswerOutput,
            List<String> corpusPassages
    ) {
        String rawOut = symbolicAnswerOutput != null ? symbolicAnswerOutput : "";
        if (session == null) {
            return new SymbolicRestorationReceipt(
                    "none", rawOut, rawOut, 0, 0, 0, false, false, System.currentTimeMillis()
            );
        }

        int restoredCount = 0;
        int unknownCount = 0;
        Matcher m = SYMBOL_TOKEN_PATTERN.matcher(rawOut);
        while (m.find()) {
            String sym = m.group(0);
            if (session.symbolToEntity().containsKey(sym)) {
                restoredCount++;
            } else {
                unknownCount++;
            }
        }

        String restored = applyInverseSubstitution(session, rawOut);
        CorpusGroundingAudit audit = groundingChecker.auditClosedCorpusGrounding(
                session.requestId() + ":rses-restore",
                "",
                restored,
                corpusPassages
        );

        String restoredSpan = extractFinalSpan(restored);
        String forbiddenNatural = (!session.forbiddenPriorSymbol().isBlank())
                ? session.symbolToEntity().getOrDefault(session.forbiddenPriorSymbol(), "")
                : "";
        boolean sameAsForbidden = !forbiddenNatural.isBlank()
                && restoredSpan.equalsIgnoreCase(forbiddenNatural.trim());

        boolean neutralized = !restoredSpan.isBlank()
                && !sameAsForbidden
                && audit.exactCorpusHits() >= 1
                && unknownCount == 0;
        boolean verified = (unknownCount == 0)
                && session.roundTripSelfVerified()
                && (audit.exactCorpusHits() >= 1 || isExemptAnswer(restoredSpan));

        if (verified) {
            successfulDecoupledRestorations.incrementAndGet();
        }
        if (neutralized) {
            priorHijacksNeutralized.incrementAndGet();
        }
        return new SymbolicRestorationReceipt(
                session.sessionId(),
                rawOut,
                restored,
                restoredCount,
                unknownCount,
                audit.exactCorpusHits(),
                neutralized,
                verified,
                System.currentTimeMillis()
        );
    }

    private static void extractCandidatesFromText(String text, Set<String> sink) {
        if (text == null || text.isBlank()) {
            return;
        }
        Matcher m = PROPER_NOUN_SPAN_PATTERN.matcher(text);
        while (m.find()) {
            String span = m.group().trim();
            if (isEligibleEntity(span)) {
                sink.add(span);
            }
        }
    }

    private static boolean isEligibleEntity(String span) {
        if (span == null || span.length() < 2 || span.length() > 64) {
            return false;
        }
        String lower = span.toLowerCase(Locale.ROOT).trim();
        if (EXEMPT_PROPER_PHRASES.contains(lower)) {
            return false;
        }
        if (lower.startsWith("__ent_")) {
            return false;
        }
        return !span.chars().allMatch(Character::isDigit);
    }

    private static String extractFinalSpan(String fullOut) {
        Matcher m = FINAL_ANSWER_PATTERN.matcher(fullOut);
        if (m.find()) {
            return m.group(1).trim();
        }
        return fullOut.trim();
    }

    private static boolean isExemptAnswer(String span) {
        String lower = span.toLowerCase(Locale.ROOT).trim();
        return "yes".equals(lower) || "no".equals(lower) || lower.matches("^[+-]?\\d+(?:\\.\\d+)?%?$");
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalSessionsCreated", totalSessionsCreated.get());
        stats.put("totalEntitiesSubstituted", totalEntitiesSubstituted.get());
        stats.put("roundTripInvariantViolations", roundTripInvariantViolations.get());
        stats.put("successfulDecoupledRestorations", successfulDecoupledRestorations.get());
        stats.put("priorHijacksNeutralized", priorHijacksNeutralized.get());
        return Collections.unmodifiableMap(stats);
    }
}

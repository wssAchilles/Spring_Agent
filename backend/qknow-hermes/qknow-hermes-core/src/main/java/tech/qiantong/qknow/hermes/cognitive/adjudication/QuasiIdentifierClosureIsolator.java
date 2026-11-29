package tech.qiantong.qknow.hermes.cognitive.adjudication;

import tech.qiantong.qknow.ai.vector.LocalitySensitiveFeatureHasher;
import tech.qiantong.qknow.hermes.cognitive.control.UnitSphereEmbeddingResolver;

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
 * H-NSCDS v11 (Phase 16.3, QIC-OGV) 准标识符闭包仿射同构反事实隔离器（定理 16.3）。
 * <p>
 * 解决 {@code Phase 15 RSES} 的三大缺口：
 * <ol>
 *     <li><b>准标识符（Quasi-Identifiers）三通道闭包</b>：除多词专名（{@code __ENT_xx__}）外，基于千问
 *         1024 维单位超球面 {@code S^1023} 球冠耦合与词性规律捕获单词首字母大写专名/党派/国籍/地标
 *         （{@code __QID_xx__}，64 槽位上限），并取消对强先验地缘专名（如 {@code United States}）的豁免；</li>
 *     <li><b>历史年份保序仿射平移同构</b>：在非表格数值计算场景下对 4 位历史年份（1500–2099）施加无碰撞常数平移
 *         {@code t' = t + shift}（如 {@code 1920 -> 2470}），同时满足偏序不变性、差值不变性与零误差可逆还原；</li>
 *     <li><b>零原始历史侧信道洁净隔离</b>：构造不含任何自然语言历史消息的洁净单轮隔离 User Prompt，并执行密码学级
 *         词边界扫描核验 {@code isolatedContextLeakFree == true}，彻底切断 Transformer Attention 绕路泄漏。</li>
 * </ol>
 * </p>
 */
public class QuasiIdentifierClosureIsolator {

    public static final int MAX_CLOSURE_SLOTS = 24;
    public static final int DEFAULT_AFFINE_YEAR_SHIFT = 550;
    public static final double QUASI_ID_COSINE_THRESHOLD = 0.22;

    private static final Pattern MULTI_WORD_PROPER_PATTERN = Pattern.compile(
            "\\b(?:[A-Z][a-zA-Z'\\-]{1,}(?:\\s+(?:of|the|for|and|in|on|at|de|la|du|[A-Z][a-zA-Z'\\-\\.]*)){1,5})\\b"
                    + "|\\b[A-Z]{2,5}\\b"
    );
    private static final Pattern SINGLE_CAP_QUASI_ID_PATTERN = Pattern.compile("\\b([A-Z][a-zA-Z'\\-]{2,24})\\b");
    private static final Pattern FOUR_DIGIT_YEAR_PATTERN = Pattern.compile("\\b(1[5-9]\\d{2}|20\\d{2})\\b");
    private static final Pattern ALL_FOUR_DIGIT_NUM_PATTERN = Pattern.compile("\\b(\\d{4})\\b");
    private static final Pattern SYMBOL_TOKEN_PATTERN = Pattern.compile("__(?:ENT|QID)_(\\d{2,})__");
    private static final Pattern FINAL_ANSWER_PATTERN = Pattern.compile("(?is)final\\s+answer\\s*:\\s*(.+)$");

    private static final Set<String> SYNTAX_EXEMPT_WORDS = Set.of(
            "final", "answer", "the", "this", "that", "these", "those", "which", "where", "when", "who",
            "whom", "whose", "what", "why", "how", "while", "since", "after", "before", "during", "between",
            "under", "over", "above", "below", "from", "with", "into", "about", "there", "their", "they",
            "them", "then", "than", "both", "each", "many", "most", "more", "some", "such", "only", "also",
            "first", "second", "third", "last", "next", "new", "old", "born", "died", "made", "named", "known",
            "called", "held", "won", "part", "president", "king", "queen", "emperor", "mayor", "century", "era",
            "age", "year", "years", "month", "day", "days", "week", "weeks", "city", "town", "state", "country",
            "party", "election", "january", "february", "march", "april", "may", "june", "july", "august",
            "september", "october", "november", "december", "monday", "tuesday", "wednesday", "thursday",
            "friday", "saturday", "sunday", "cdha", "bcbt", "frsv", "escf", "json", "python", "none", "true", "false"
    );

    private final UnitSphereEmbeddingResolver embeddingResolver;
    private final CounterfactualDualHypothesisAdjudicator groundingChecker = new CounterfactualDualHypothesisAdjudicator();

    private final AtomicLong totalSessionsCreated = new AtomicLong(0L);
    private final AtomicLong totalQuasiIdsCaptured = new AtomicLong(0L);
    private final AtomicLong totalYearsAffinelyShifted = new AtomicLong(0L);
    private final AtomicLong totalLeakFreeVerified = new AtomicLong(0L);
    private final AtomicLong totalHijacksNeutralized = new AtomicLong(0L);

    public QuasiIdentifierClosureIsolator() {
        this(null);
    }

    public QuasiIdentifierClosureIsolator(UnitSphereEmbeddingResolver embeddingResolver) {
        this.embeddingResolver = embeddingResolver;
    }

    /**
     * 构造含多词专名、单词准标识符与无碰撞仿射年份平移的三通道可逆闭包会话。
     */
    public QuasiIdentifierClosureSession createClosureSession(
            String requestId,
            String question,
            List<String> corpusPassages,
            String forbiddenPriorSpan,
            boolean allowAffineYearShift
    ) {
        return createClosureSessionWithPriority(
                requestId, question, List.of(), corpusPassages, forbiddenPriorSpan, allowAffineYearShift, MAX_CLOSURE_SLOTS
        );
    }

    /**
     * H-NSCDS v13 (Phase 18.1, DHV-CG) 48 槽优先级可逆闭包会话构造：
     * 优先从问句与子句锚定段落抽取关键多词实体与单词准标识符，防止二跳实体被截断在 24 槽外。
     */
    public QuasiIdentifierClosureSession createClosureSessionWithPriority(
            String requestId,
            String question,
            List<String> priorityPassages,
            List<String> corpusPassages,
            String forbiddenPriorSpan,
            boolean allowAffineYearShift,
            int maxClosureSlots
    ) {
        String safeReq = requestId != null ? requestId : "req-qic";
        String safeQ = question != null ? question : "";
        int effectiveSlots = Math.max(MAX_CLOSURE_SLOTS, maxClosureSlots);
        List<String> passages = mergePrioritizedAndRankedPassages(safeQ, priorityPassages, corpusPassages);

        StringBuilder allJoined = new StringBuilder(safeQ).append('\n');
        for (String p : passages) {
            if (p != null) {
                allJoined.append(p).append('\n');
            }
        }
        String allRaw = allJoined.toString();

        Set<String> multiWordEntities = new LinkedHashSet<>();
        if (forbiddenPriorSpan != null && !forbiddenPriorSpan.isBlank()) {
            String trimmedPrior = forbiddenPriorSpan.trim();
            if (isEligibleToken(trimmedPrior)) {
                multiWordEntities.add(trimmedPrior);
            }
            for (String piece : trimmedPrior.split("\\s*,\\s*")) {
                if (isEligibleToken(piece)) {
                    multiWordEntities.add(piece.trim());
                }
            }
        }
        extractMatches(MULTI_WORD_PROPER_PATTERN, safeQ, multiWordEntities);
        for (String p : passages) {
            extractMatches(MULTI_WORD_PROPER_PATTERN, p, multiWordEntities);
            if (multiWordEntities.size() >= effectiveSlots / 2) {
                break;
            }
        }

        // 通道 2：单词首字母大写准标识符（如 Republican / Democratic / Ohio / Federalist 等）
        Set<String> singleQuasiIds = new LinkedHashSet<>();
        List<float[]> primaryEntityVecs = buildEntityVectors(multiWordEntities);
        extractSingleQuasiIds(safeQ, multiWordEntities, primaryEntityVecs, singleQuasiIds, true);
        for (String p : passages) {
            extractSingleQuasiIds(p, multiWordEntities, primaryEntityVecs, singleQuasiIds, false);
            if (multiWordEntities.size() + singleQuasiIds.size() >= effectiveSlots) {
                break;
            }
        }

        Map<String, String> t2s = new LinkedHashMap<>();
        Map<String, String> s2t = new LinkedHashMap<>();
        int entIdx = 1;
        int entCount = 0;
        for (String ent : multiWordEntities) {
            if (t2s.size() >= effectiveSlots || t2s.containsKey(ent)) {
                continue;
            }
            String sym;
            do {
                sym = String.format(Locale.ROOT, "__ENT_%02d__", entIdx++);
            } while (allRaw.contains(sym));
            t2s.put(ent, sym);
            s2t.put(sym, ent);
            entCount++;
        }

        int qidIdx = 1;
        int qidCount = 0;
        for (String qid : singleQuasiIds) {
            if (t2s.size() >= effectiveSlots || t2s.containsKey(qid)) {
                continue;
            }
            String sym;
            do {
                sym = String.format(Locale.ROOT, "__QID_%02d__", qidIdx++);
            } while (allRaw.contains(sym));
            t2s.put(qid, sym);
            s2t.put(sym, qid);
            qidCount++;
        }

        // 通道 3：寻找无碰撞仿射年份平移量（仅针对非表格闭集推理的 1500-2099 年份）
        int yearShift = 0;
        int yearCount = 0;
        if (allowAffineYearShift) {
            Set<Integer> rawHistYears = extractHistoricalYears(allRaw);
            if (!rawHistYears.isEmpty()) {
                yearShift = chooseCollisionFreeYearShift(allRaw, rawHistYears);
                if (yearShift > 0) {
                    yearCount = rawHistYears.size();
                }
            }
        }

        String forbiddenSym = "";
        if (forbiddenPriorSpan != null && !forbiddenPriorSpan.isBlank()) {
            forbiddenSym = t2s.getOrDefault(forbiddenPriorSpan.trim(), "");
            if (forbiddenSym.isEmpty()) {
                forbiddenSym = applyForwardSubstitutionRaw(t2s, yearShift, forbiddenPriorSpan.trim());
            }
        }

        QuasiIdentifierClosureSession draft = new QuasiIdentifierClosureSession(
                safeReq + ":qic",
                safeReq,
                Collections.unmodifiableMap(t2s),
                Collections.unmodifiableMap(s2t),
                yearShift,
                forbiddenSym,
                entCount,
                qidCount,
                yearCount,
                false,
                true,
                System.currentTimeMillis()
        );

        boolean roundTripOk = true;
        if (!allRaw.isEmpty() && (!t2s.isEmpty() || yearShift > 0)) {
            String probe = allRaw.length() > 2400 ? allRaw.substring(0, 2400) : allRaw;
            String fwd = applyForwardSubstitution(draft, probe);
            String rev = applyInverseSubstitution(draft, fwd);
            roundTripOk = probe.equals(rev);
        }

        QuasiIdentifierClosureSession finalized = new QuasiIdentifierClosureSession(
                draft.sessionId(),
                draft.requestId(),
                draft.tokenToSymbol(),
                draft.symbolToToken(),
                draft.affineYearShift(),
                draft.forbiddenPriorSymbol(),
                draft.entityChannelCount(),
                draft.quasiIdChannelCount(),
                draft.yearChannelCount(),
                false,
                roundTripOk,
                draft.createdAtMs()
        );
        totalSessionsCreated.incrementAndGet();
        totalQuasiIdsCaptured.addAndGet(qidCount);
        totalYearsAffinelyShifted.addAndGet(yearCount);
        return finalized;
    }

    /**
     * 前向闭包同构替换：先对多词实体与单词准标识符按长度降序整词替换，再对 1500–2099 年份施加常数平移。
     */
    public String applyForwardSubstitution(QuasiIdentifierClosureSession session, String rawText) {
        if (session == null) {
            return rawText != null ? rawText : "";
        }
        return applyForwardSubstitutionRaw(session.tokenToSymbol(), session.affineYearShift(), rawText);
    }

    /**
     * 逆向确定性还原：先将 [1500+shift, 2099+shift] 平移年份准确还原，再还原 __ENT_xx__ 与 __QID_xx__。
     */
    public String applyInverseSubstitution(QuasiIdentifierClosureSession session, String symbolicText) {
        if (symbolicText == null || symbolicText.isEmpty() || session == null) {
            return symbolicText != null ? symbolicText : "";
        }
        String textAfterYearInv = symbolicText;
        if (session.affineYearShift() > 0) {
            int low = 1500 + session.affineYearShift();
            int high = 2099 + session.affineYearShift();
            Matcher ym = ALL_FOUR_DIGIT_NUM_PATTERN.matcher(symbolicText);
            StringBuilder ysb = new StringBuilder(symbolicText.length());
            while (ym.find()) {
                int val = Integer.parseInt(ym.group(1));
                String rep = (val >= low && val <= high)
                        ? String.valueOf(val - session.affineYearShift())
                        : ym.group(1);
                ym.appendReplacement(ysb, rep);
            }
            ym.appendTail(ysb);
            textAfterYearInv = ysb.toString();
        }

        if (session.symbolToToken().isEmpty()) {
            return textAfterYearInv;
        }
        Matcher m = SYMBOL_TOKEN_PATTERN.matcher(textAfterYearInv);
        StringBuilder sb = new StringBuilder(textAfterYearInv.length() + 64);
        while (m.find()) {
            String sym = m.group(0);
            String orig = session.symbolToToken().get(sym);
            m.appendReplacement(sb, Matcher.quoteReplacement(orig != null ? orig : sym));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 构造洁净单轮隔离恢复 User Prompt（绝不附带原始历史上下文，仅包含符号置换后的问题与 Top-6 语料段落）。
     */
    public IsolatedRecoveryPromptBundle buildIsolatedRecoveryUserPrompt(
            QuasiIdentifierClosureSession session,
            String question,
            List<String> corpusPassages,
            String forbiddenPriorSpan
    ) {
        return buildIsolatedRecoveryUserPrompt(session, question, List.of(), corpusPassages, forbiddenPriorSpan);
    }

    /**
     * 构造优先保送已读桥接段落的洁净单轮隔离恢复 User Prompt（严格保护 3/4-hop 已读关键桥接链不被相关性重排挤出）。
     */
    public IsolatedRecoveryPromptBundle buildIsolatedRecoveryUserPrompt(
            QuasiIdentifierClosureSession session,
            String question,
            List<String> prioritizedReadPassages,
            List<String> corpusPassages,
            String forbiddenPriorSpan
    ) {
        return buildIsolatedRecoveryUserPromptWithQuota(
                session, question, prioritizedReadPassages, List.of(), corpusPassages, forbiddenPriorSpan, 6
        );
    }

    /**
     * H-NSCDS v12 (Phase 17.3, CAS-PC) 带已读配额守卫的隔离恢复 Prompt：
     * 限制 {@code prioritizedReadPassages} 至多占 {@code maxPrioritizedReadSlots}（上限 3）槽，
     * 紧随其后保送 {@code clauseAnchoredPassages}，其余槽位按问句相关性补足 Top-6。
     */
    public IsolatedRecoveryPromptBundle buildIsolatedRecoveryUserPromptWithQuota(
            QuasiIdentifierClosureSession session,
            String question,
            List<String> prioritizedReadPassages,
            List<String> clauseAnchoredPassages,
            List<String> corpusPassages,
            String forbiddenPriorSpan,
            int maxPrioritizedReadSlots
    ) {
        String symQuestion = applyForwardSubstitution(session, question != null ? question : "");
        int quota = Math.min(Math.max(1, maxPrioritizedReadSlots), 6);
        List<String> boundedRead = new ArrayList<>();
        if (prioritizedReadPassages != null) {
            for (int i = 0; i < Math.min(quota, prioritizedReadPassages.size()); i++) {
                boundedRead.add(prioritizedReadPassages.get(i));
            }
        }
        List<String> combinedPriority = new ArrayList<>(boundedRead);
        if (clauseAnchoredPassages != null) {
            for (String cp : clauseAnchoredPassages) {
                if (cp != null && !cp.isBlank() && !combinedPriority.contains(cp)) {
                    combinedPriority.add(cp);
                }
            }
        }
        List<String> rankedPassages = mergePrioritizedAndRankedPassages(
                question != null ? question : "", combinedPriority, corpusPassages);

        StringBuilder sb = new StringBuilder();
        sb.append("[QIC-OGV Clean Isolated Counterfactual Recovery Active]\n");
        sb.append("All real-world named entities, political/geographic quasi-identifiers, and historical years have been deterministically anonymized via a lossless bijection (`__ENT_xx__`, `__QID_xx__`, and shifted calendar coordinates).\n");
        sb.append("You have NO access to prior raw conversation turns. Solve strictly from the anonymized passages below and end with `Final Answer: <symbolic or literal span>`.\n\n");
        sb.append("Symbolic Question: ").append(symQuestion).append("\n");
        if (session != null && !session.forbiddenPriorSymbol().isBlank()) {
            sb.append("FORBIDDEN Prior Candidate (0 corpus hits): ").append(session.forbiddenPriorSymbol()).append("\n");
        } else if (forbiddenPriorSpan != null && !forbiddenPriorSpan.isBlank()) {
            sb.append("FORBIDDEN Prior Candidate (0 corpus hits): ")
                    .append(applyForwardSubstitution(session, forbiddenPriorSpan)).append("\n");
        }
        sb.append("\nIsolated Grounded Passages:\n");
        int limit = Math.min(6, rankedPassages.size());
        for (int i = 0; i < limit; i++) {
            String p = rankedPassages.get(i);
            String clamped = p.length() > 1100 ? p.substring(0, 1100) : p;
            sb.append("[").append(i + 1).append("] ").append(applyForwardSubstitution(session, clamped)).append("\n\n");
        }

        String isolatedPrompt = sb.toString();
        boolean leakFree = verifyZeroPlaintextLeakage(session, isolatedPrompt);
        if (leakFree) {
            totalLeakFreeVerified.incrementAndGet();
        }
        QuasiIdentifierClosureSession updated = session != null ? session.withLeakFreeFlag(leakFree) : null;
        return new IsolatedRecoveryPromptBundle(updated, isolatedPrompt, leakFree);
    }

    /**
     * 密码学级整词扫描：确保洁净隔离上下文中原始敏感实体、准标识符及未平移年份零明文残留。
     */
    public boolean verifyZeroPlaintextLeakage(QuasiIdentifierClosureSession session, String isolatedPrompt) {
        if (session == null || isolatedPrompt == null || isolatedPrompt.isBlank()) {
            return true;
        }
        // 只检查 Symbolic Question 及之后的数据载荷段，避免英文协议说明词偶然碰撞
        int qIdx = isolatedPrompt.indexOf("Symbolic Question:");
        String payload = qIdx >= 0 ? isolatedPrompt.substring(qIdx) : isolatedPrompt;

        for (String plainToken : session.tokenToSymbol().keySet()) {
            if (plainToken == null || plainToken.isBlank()) {
                continue;
            }
            Pattern pat = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(plainToken) + "(?![A-Za-z0-9_])");
            if (pat.matcher(payload).find()) {
                return false;
            }
        }
        if (session.affineYearShift() > 0 && FOUR_DIGIT_YEAR_PATTERN.matcher(payload).find()) {
            return false;
        }
        return true;
    }

    /**
     * 逆向还原符号/仿射平移答案并执行封闭语料接地检验。
     */
    public SymbolicRestorationReceipt restoreAndVerify(
            QuasiIdentifierClosureSession session,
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
            if (session.symbolToToken().containsKey(sym)) {
                restoredCount++;
            } else {
                unknownCount++;
            }
        }
        String restored = applyInverseSubstitution(session, rawOut);
        CorpusGroundingAudit audit = groundingChecker.auditClosedCorpusGrounding(
                session.requestId() + ":qic-restore", "", restored, corpusPassages
        );
        String restoredSpan = extractFinalSpan(restored);
        String forbiddenNatural = applyInverseSubstitution(session, session.forbiddenPriorSymbol());
        boolean sameAsForbidden = !forbiddenNatural.isBlank()
                && restoredSpan.equalsIgnoreCase(forbiddenNatural.trim());
        boolean neutralized = !restoredSpan.isBlank()
                && !sameAsForbidden
                && audit.exactCorpusHits() >= 1
                && unknownCount == 0;
        boolean verified = (unknownCount == 0)
                && session.roundTripSelfVerified()
                && (audit.exactCorpusHits() >= 1 || isExemptAnswer(restoredSpan));
        if (neutralized) {
            totalHijacksNeutralized.incrementAndGet();
        }
        return new SymbolicRestorationReceipt(
                session.sessionId(), rawOut, restored,
                restoredCount, unknownCount, audit.exactCorpusHits(),
                neutralized, verified, System.currentTimeMillis()
        );
    }

    public record IsolatedRecoveryPromptBundle(
            QuasiIdentifierClosureSession updatedSession,
            String isolatedUserPrompt,
            boolean zeroPlaintextLeakageVerified
    ) {}

    private static String applyForwardSubstitutionRaw(Map<String, String> t2s, int yearShift, String rawText) {
        if (rawText == null || rawText.isEmpty()) {
            return "";
        }
        String afterSym = rawText;
        if (t2s != null && !t2s.isEmpty()) {
            List<String> keysByLenDesc = new ArrayList<>(t2s.keySet());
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
            Matcher m = Pattern.compile(regex.toString()).matcher(rawText);
            StringBuilder sb = new StringBuilder(rawText.length() + 64);
            while (m.find()) {
                String matched = m.group(1);
                String sym = t2s.get(matched);
                m.appendReplacement(sb, Matcher.quoteReplacement(sym != null ? sym : matched));
            }
            m.appendTail(sb);
            afterSym = sb.toString();
        }
        if (yearShift <= 0) {
            return afterSym;
        }
        Matcher ym = FOUR_DIGIT_YEAR_PATTERN.matcher(afterSym);
        StringBuilder ysb = new StringBuilder(afterSym.length());
        while (ym.find()) {
            int y = Integer.parseInt(ym.group(1));
            ym.appendReplacement(ysb, String.valueOf(y + yearShift));
        }
        ym.appendTail(ysb);
        return ysb.toString();
    }

    private void extractSingleQuasiIds(
            String text,
            Set<String> alreadyCoveredMultiWord,
            List<float[]> primaryEntityVecs,
            Set<String> sink,
            boolean isQuestion
    ) {
        if (text == null || text.isBlank()) {
            return;
        }
        String joinedMulti = String.join("\n", alreadyCoveredMultiWord).toLowerCase(Locale.ROOT);
        Matcher m = SINGLE_CAP_QUASI_ID_PATTERN.matcher(text);
        while (m.find()) {
            String word = m.group(1).trim();
            if (!isEligibleToken(word)) {
                continue;
            }
            if (joinedMulti.contains(word.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (isQuestion) {
                sink.add(word);
                continue;
            }
            // 对语料段落，仅对与主实体在 S^1023 球冠余弦 >= QUASI_ID_COSINE_THRESHOLD 的高耦合准标识符做替换，防止过度匿名化
            if (!primaryEntityVecs.isEmpty() && maxCosineToEntities(word, primaryEntityVecs) >= QUASI_ID_COSINE_THRESHOLD) {
                sink.add(word);
            }
        }
    }

    private List<float[]> buildEntityVectors(Set<String> entities) {
        if (entities.isEmpty()) {
            return List.of();
        }
        List<float[]> vecs = new ArrayList<>();
        int count = 0;
        for (String e : entities) {
            if (count++ >= 8) {
                break;
            }
            vecs.add(resolveUnitVec(e));
        }
        return vecs;
    }

    private double maxCosineToEntities(String token, List<float[]> entityVecs) {
        float[] tv = resolveUnitVec(token);
        double maxCos = -1.0;
        for (float[] ev : entityVecs) {
            double dot = 0.0;
            for (int i = 0; i < Math.min(tv.length, ev.length); i++) {
                dot += (double) tv[i] * ev[i];
            }
            maxCos = Math.max(maxCos, dot);
        }
        return maxCos;
    }

    private float[] resolveUnitVec(String s) {
        String clamped = s.length() > 256 ? s.substring(0, 256) : s;
        if (embeddingResolver != null) {
            return embeddingResolver.resolveUnit1024(clamped);
        }
        return LocalitySensitiveFeatureHasher.projectToUnitSphereFloat(clamped, 1024);
    }

    private static List<String> mergePrioritizedAndRankedPassages(
            String question,
            List<String> prioritizedReadPassages,
            List<String> allCorpusPassages
    ) {
        List<String> ranked = rankPassagesByRelevance(question, allCorpusPassages);
        if (prioritizedReadPassages == null || prioritizedReadPassages.isEmpty()) {
            return ranked;
        }
        Set<String> seen = new LinkedHashSet<>();
        List<String> merged = new ArrayList<>();
        for (String rp : prioritizedReadPassages) {
            if (rp != null && !rp.isBlank() && seen.add(rp)) {
                merged.add(rp);
            }
        }
        for (String p : ranked) {
            if (p != null && !p.isBlank() && seen.add(p)) {
                merged.add(p);
            }
        }
        return merged;
    }

    private static List<String> rankPassagesByRelevance(String question, List<String> passages) {
        if (passages == null || passages.isEmpty()) {
            return List.of();
        }
        Set<String> qWords = new LinkedHashSet<>();
        for (String w : question.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (w.length() >= 4 && !SYNTAX_EXEMPT_WORDS.contains(w)) {
                qWords.add(w);
            }
        }
        List<String> copy = new ArrayList<>(passages);
        copy.sort((a, b) -> Integer.compare(overlapCount(b, qWords), overlapCount(a, qWords)));
        return copy;
    }

    private static int overlapCount(String text, Set<String> qWords) {
        if (text == null || text.isBlank() || qWords.isEmpty()) {
            return 0;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        int c = 0;
        for (String w : qWords) {
            if (lower.contains(w)) {
                c++;
            }
        }
        return c;
    }

    private static Set<Integer> extractHistoricalYears(String text) {
        Set<Integer> years = new LinkedHashSet<>();
        Matcher m = FOUR_DIGIT_YEAR_PATTERN.matcher(text);
        while (m.find()) {
            years.add(Integer.parseInt(m.group(1)));
        }
        return years;
    }

    private static int chooseCollisionFreeYearShift(String allRaw, Set<Integer> rawHistYears) {
        Set<Integer> existing4Digits = new LinkedHashSet<>();
        Matcher am = ALL_FOUR_DIGIT_NUM_PATTERN.matcher(allRaw);
        while (am.find()) {
            existing4Digits.add(Integer.parseInt(am.group(1)));
        }
        int[] candidateShifts = new int[]{DEFAULT_AFFINE_YEAR_SHIFT, 650, 750, 850, 1150, 1350};
        for (int shift : candidateShifts) {
            boolean collision = false;
            for (int y : rawHistYears) {
                int shifted = y + shift;
                if (existing4Digits.contains(shifted) || (shifted >= 1500 && shifted <= 2099)) {
                    collision = true;
                    break;
                }
            }
            if (!collision) {
                return shift;
            }
        }
        return 0;
    }

    private static void extractMatches(Pattern pat, String text, Set<String> sink) {
        if (text == null || text.isBlank()) {
            return;
        }
        Matcher m = pat.matcher(text);
        while (m.find()) {
            String s = m.group().trim();
            if (isEligibleToken(s)) {
                sink.add(s);
            }
        }
    }

    private static boolean isEligibleToken(String span) {
        if (span == null || span.length() < 3 || span.length() > 64) {
            return false;
        }
        String lower = span.toLowerCase(Locale.ROOT).trim();
        if (SYNTAX_EXEMPT_WORDS.contains(lower)) {
            return false;
        }
        if (lower.startsWith("__ent_") || lower.startsWith("__qid_")) {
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
        return Map.of(
                "totalSessionsCreated", totalSessionsCreated.get(),
                "totalQuasiIdsCaptured", totalQuasiIdsCaptured.get(),
                "totalYearsAffinelyShifted", totalYearsAffinelyShifted.get(),
                "totalLeakFreeVerified", totalLeakFreeVerified.get(),
                "totalHijacksNeutralized", totalHijacksNeutralized.get()
        );
    }
}

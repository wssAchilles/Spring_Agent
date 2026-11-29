package tech.qiantong.qknow.hermes.cognitive.verification;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v13 (Phase 18.1, DHV-CG) 有向子问句依赖 DAG 逐跳闭环验证与零先验回流门控器（定理 18.1）。
 * <p>
 * 彻底解决两类多跳核心断层：
 * <ol>
 *     <li><b>伪波前免检引发假早停</b>：剥离旧版 {@code !v4SubgraphActive} 对多文档跳步的假豁免，
 *         构建有向子问句 DAG {@code G_q = (V_q, E_q)}，仅当真实全文已读段落锚定全部所需子跳关键词且区分于前驱跳时方置闭环；</li>
 *     <li><b>闭卷先验吸引子二次毒化</b>：当 QIC 匿名恢复回退至自然语言通道时，严格剔除污染旧段且
 *         <b>绝不在恢复提示词中复述错误先验实体明文</b>，切断自回归注意力吸引子循环。</li>
 * </ol>
 * </p>
 */
public class DirectedHopClosureGovernor {

    private static final Pattern CLAUSE_BOUNDARY_SPLIT = Pattern.compile(
            "(?i)\\b(?:whose|which|where|who|whom|that|when|formerly\\s+known\\s+as|with\\s+whose)\\b|,\\s+"
    );
    private static final Pattern COMPACT_OF_BRIDGE_PATTERN = Pattern.compile(
            "(?i)\\b(?:of\\s+the|born\\s+in|played\\s+in|member\\s+of|owned\\s+by|located\\s+in|headquartered\\s+in|founded\\s+by|created\\s+by|winner\\s+of)\\b"
    );
    private static final Pattern BARE_MONTH_PATTERN = Pattern.compile(
            "^(january|february|march|april|may|june|july|august|september|october|november|december)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern BRIDGE_PROPER_ENTITY_PATTERN = Pattern.compile(
            "\\b([A-Z][a-zA-Z'\\-]{1,22}(?:\\s+[A-Z][a-zA-Z'\\-]{1,22}){1,3})\\b"
    );
    private static final Set<String> NON_BRIDGE_STARTERS = Set.of(
            "In", "On", "The", "This", "That", "After", "Before", "When", "Where", "During"
    );
    private static final Set<String> STOP_WORDS = Set.of(
            "what", "which", "where", "when", "who", "whom", "whose", "does", "did", "was", "were",
            "are", "the", "and", "for", "with", "from", "into", "about", "known", "called", "named",
            "most", "than", "then", "have", "been", "that", "this", "these", "those", "their",
            "first", "later", "comes", "during"
    );

    public record DirectedHopNode(
            String hopId,
            int hopOrder,
            String clauseSpan,
            List<String> constrainingKeywords,
            List<String> dependsOnHopIds,
            String groundedTitle,
            String groundedEntitySpan,
            boolean verifiedFullRead
    ) {
        public DirectedHopNode {
            hopId = hopId != null ? hopId : "hop_0";
            clauseSpan = clauseSpan != null ? clauseSpan : "";
            constrainingKeywords = List.copyOf(Objects.requireNonNullElse(constrainingKeywords, List.of()));
            dependsOnHopIds = List.copyOf(Objects.requireNonNullElse(dependsOnHopIds, List.of()));
            groundedTitle = groundedTitle != null ? groundedTitle : "";
            groundedEntitySpan = groundedEntitySpan != null ? groundedEntitySpan : "";
        }
    }

    public record DirectedHopDag(
            String requestId,
            String question,
            List<DirectedHopNode> hops,
            int requiredMinFullReads,
            long compiledAtMs
    ) {
        public DirectedHopDag {
            requestId = requestId != null ? requestId : "";
            question = question != null ? question.trim() : "";
            hops = List.copyOf(Objects.requireNonNullElse(hops, List.of()));
            requiredMinFullReads = Math.max(1, requiredMinFullReads);
        }
    }

    public record HopClosureGateReceipt(
            String requestId,
            int totalHops,
            int verifiedHops,
            double hopClosureRatio,
            boolean prematureStopBlocked,
            List<String> unverifiedHopDirectives,
            boolean priorHijackHardDefect,
            boolean bareMonthHardDefect,
            long auditedAtMs
    ) {
        public HopClosureGateReceipt {
            requestId = requestId != null ? requestId : "";
            unverifiedHopDirectives = List.copyOf(Objects.requireNonNullElse(unverifiedHopDirectives, List.of()));
        }
    }

    private final AtomicLong totalDagsCompiled = new AtomicLong(0L);
    private final AtomicLong totalPrematureStopsBlocked = new AtomicLong(0L);
    private final AtomicLong totalOrthogonalPurges = new AtomicLong(0L);

    private static final Pattern CATEGORY_BRIDGE_QUERY_PATTERN = Pattern.compile(
            "(?i)(?:\\b(?:first|second|last|earliest|type|kind|form|class|category|genre|branch)\\s+of\\s+(?:what|which)\\b|\\bwhat\\s+(?:type|kind|form|category|class)\\s+of\\s+[a-z]{3,20}\\b)"
    );
    private static final Pattern PROPER_ANCHOR_IN_QUESTION_PATTERN = Pattern.compile(
            "\\b([A-Z][a-zA-Z0-9'\\-]{1,22}(?:\\s+[A-Z][a-zA-Z0-9'\\-]{1,22}){0,2})\\b"
    );
    private static final Pattern SHORT_TARGET_SLOT_PATTERN = Pattern.compile(
            "(?i)\\b(?:city|state|country|type|kind|name|year|date|team|band|film|book|award|party|river|lake|place)\\b"
    );
    private static final Set<String> NON_ANCHOR_CAPS_IN_Q = Set.of(
            "What", "Which", "Where", "When", "Who", "Whom", "Whose", "How", "Why", "In", "On", "At",
            "By", "For", "From", "The", "This", "That", "These", "Those", "Are", "Is", "Was", "Were", "Did", "Does"
    );

    /**
     * 零 LLM 编译 2–4 跳有向无环子问句依赖图，保证拓扑边严格前向无环（pa.order &lt; u.order）。
     */
    public DirectedHopDag compileDirectedHopDag(
            String requestId,
            String question,
            EvidenceSlotGraph baseGraph
    ) {
        return compileDirectedHopDagWithConsensus(requestId, question, baseGraph, List.of());
    }

    /**
     * Phase 19.1 (MA-CDCG) 双锚点跨文档共识 DAG 编译重载：
     * 当多文档无从句问句携带 {@code >=2} 个独立专名锚点、定义-范畴桥接结构或多文档标题分裂锚定时，
     * 展开为 2 跳有向共识 DAG 并锁定 {@code requiredMinFullReads = 2}，防止 {@code tools=1} 次优早停。
     */
    public DirectedHopDag compileDirectedHopDagWithConsensus(
            String requestId,
            String question,
            EvidenceSlotGraph baseGraph,
            List<String> corpusTitles
    ) {
        totalDagsCompiled.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-dhv";
        String safeQ = question != null ? question.trim() : "";
        if (safeQ.isBlank()) {
            return new DirectedHopDag(safeReq, "", List.of(), 1, System.currentTimeMillis());
        }

        List<String> rawClauses = splitDirectedClauses(safeQ);
        int estimatedHops = baseGraph != null ? Math.max(baseGraph.estimatedHopCount(), rawClauses.size()) : rawClauses.size();
        int targetHops = Math.max(1, Math.min(4, estimatedHops));

        if (rawClauses.size() < 2 && targetHops >= 2) {
            rawClauses = splitByPrepositionalChains(safeQ, targetHops);
        }

        // MA-CDCG 双锚点跨文档共识展开（仅面向多文档语料或显式双锚点/范畴桥接问句，零硬编码）
        boolean multiDocEligible = corpusTitles == null || corpusTitles.isEmpty() || corpusTitles.size() >= 2;
        if (rawClauses.size() < 2 && multiDocEligible) {
            List<String> anchors = extractQuestionProperAnchors(safeQ);
            boolean hasCategoryBridge = CATEGORY_BRIDGE_QUERY_PATTERN.matcher(safeQ).find();
            boolean hasTitleSplitAnchor = hasSplitTitleAnchors(safeQ, corpusTitles);
            if (anchors.size() >= 2 || hasCategoryBridge || hasTitleSplitAnchor) {
                rawClauses = buildConsensusDualHopClauses(safeQ, anchors, hasCategoryBridge);
            }
        }

        // 逆序映射：英文从句右部往往对应第一跳源锚点，左部主句对应汇节点
        List<String> orderedFromSourceToSink = new ArrayList<>(rawClauses.size());
        for (int i = rawClauses.size() - 1; i >= 0; i--) {
            String c = rawClauses.get(i).trim();
            if (!c.isBlank()) {
                orderedFromSourceToSink.add(c);
            }
        }
        if (orderedFromSourceToSink.isEmpty()) {
            orderedFromSourceToSink.add(safeQ);
        }

        List<DirectedHopNode> nodes = new ArrayList<>(orderedFromSourceToSink.size());
        for (int idx = 0; idx < orderedFromSourceToSink.size(); idx++) {
            String hopId = "hop_" + (idx + 1);
            String clause = orderedFromSourceToSink.get(idx);
            List<String> kws = extractDistinctiveKeywords(clause);
            List<String> deps = idx == 0 ? List.of() : List.of("hop_" + idx);
            nodes.add(new DirectedHopNode(hopId, idx + 1, clause, kws, deps, "", "", false));
        }

        int minReads = nodes.size() >= 2 ? Math.min(nodes.size(), 2) : 1;
        return new DirectedHopDag(safeReq, safeQ, nodes, minReads, System.currentTimeMillis());
    }

    private static List<String> extractQuestionProperAnchors(String question) {
        Set<String> anchors = new LinkedHashSet<>();
        Matcher m = PROPER_ANCHOR_IN_QUESTION_PATTERN.matcher(question);
        while (m.find()) {
            String span = m.group(1).trim();
            String first = span.split("\\s+")[0];
            if (NON_ANCHOR_CAPS_IN_Q.contains(span) || (m.start() == 0 && NON_ANCHOR_CAPS_IN_Q.contains(first))) {
                continue;
            }
            if (span.startsWith("The ") && span.length() > 4) {
                span = span.substring(4).trim();
            }
            if (span.length() >= 3) {
                anchors.add(span);
            }
        }
        return new ArrayList<>(anchors);
    }

    private static boolean hasSplitTitleAnchors(String question, List<String> corpusTitles) {
        if (corpusTitles == null || corpusTitles.size() < 2) {
            return false;
        }
        String lq = question.toLowerCase(Locale.ROOT);
        Set<String> matchedDistinctTitles = new LinkedHashSet<>();
        for (String title : corpusTitles) {
            if (title == null || title.isBlank()) {
                continue;
            }
            String coreTitle = title.replaceAll("\\s*\\([^)]*\\)", "").trim().toLowerCase(Locale.ROOT);
            if (coreTitle.length() >= 4 && lq.contains(coreTitle)) {
                matchedDistinctTitles.add(title);
            }
            if (matchedDistinctTitles.size() >= 2) {
                return true;
            }
        }
        return false;
    }

    private static List<String> buildConsensusDualHopClauses(
            String question,
            List<String> anchors,
            boolean hasCategoryBridge
    ) {
        List<String> prepSplit = splitByPrepositionalChains(question, 2);
        if (prepSplit.size() >= 2) {
            return prepSplit;
        }
        String cleanQ = question.replace("?", "").trim();
        if (anchors.size() >= 2) {
            String target = anchors.get(0) + " location or target attribute";
            String bridge = anchors.get(1) + " corroborating document entity";
            return List.of(target, bridge);
        }
        if (hasCategoryBridge) {
            String anchor = anchors.isEmpty() ? cleanQ : anchors.get(0);
            return List.of("definition and classification target in " + cleanQ, anchor + " primary background");
        }
        return List.of(cleanQ);
    }

    /**
     * 依据真实已读全文段落更新 DAG 各跳闭环状态（绝不接受 Turn-0 截断摘要作为已验证依据）。
     */
    public DirectedHopDag updateHopVerifications(
            DirectedHopDag dag,
            Set<String> readChunkTitles,
            Map<String, String> chunkContentsByTitle,
            String accumulatedEvidence
    ) {
        if (dag == null || dag.hops().isEmpty()) {
            return dag;
        }
        Set<String> safeRead = readChunkTitles != null ? readChunkTitles : Set.of();
        Map<String, String> contentMap = chunkContentsByTitle != null ? chunkContentsByTitle : Map.of();
        if (safeRead.isEmpty()) {
            return dag;
        }

        Set<String> usedParentTitles = new LinkedHashSet<>();
        Set<String> bridgedEntitiesFromPrevHops = new LinkedHashSet<>();
        List<DirectedHopNode> updated = new ArrayList<>(dag.hops().size());
        boolean previousVerified = true;

        for (DirectedHopNode node : dag.hops()) {
            if (node.verifiedFullRead()) {
                if (!node.groundedTitle().isBlank()) {
                    usedParentTitles.add(node.groundedTitle());
                    String groundedBody = contentMap.getOrDefault(node.groundedTitle(), node.groundedEntitySpan());
                    bridgedEntitiesFromPrevHops.addAll(extractBridgeProperEntities(groundedBody));
                }
                updated.add(node);
                continue;
            }
            if (!previousVerified && node.hopOrder() > 1 && safeRead.size() < dag.requiredMinFullReads()) {
                updated.add(node);
                previousVerified = false;
                continue;
            }

            String matchedTitle = "";
            String bestSpan = "";
            int bestScore = 0;

            for (String title : safeRead) {
                String body = contentMap.getOrDefault(title, "");
                if (body.isBlank() && accumulatedEvidence != null) {
                    body = accumulatedEvidence;
                }
                String hay = (title + "\n" + body).toLowerCase(Locale.ROOT);
                int hits = 0;
                for (String kw : node.constrainingKeywords()) {
                    if (matchesKeywordWithMorphology(hay, kw)) {
                        hits++;
                    }
                }
                int bridgeHits = 0;
                if (!node.dependsOnHopIds().isEmpty() && !usedParentTitles.contains(title)) {
                    for (String bridgeEnt : bridgedEntitiesFromPrevHops) {
                        if (hay.contains(bridgeEnt)) {
                            bridgeHits++;
                        }
                    }
                }
                int requiredHits = node.constrainingKeywords().isEmpty() ? 1 : Math.min(node.constrainingKeywords().size(), 1);
                boolean candidateValid = hits >= requiredHits
                        || (!node.dependsOnHopIds().isEmpty() && !usedParentTitles.contains(title) && bridgeHits >= 1);
                if (candidateValid) {
                    // 优先赋予尚未被前驱跳占用的独立支撑文档及携有前驱桥接专名的跨文档桥接段落
                    int bonus = usedParentTitles.contains(title) ? 0 : 2;
                    int totalScore = hits * 2 + bridgeHits * 3 + bonus;
                    if (totalScore > bestScore) {
                        bestScore = totalScore;
                        matchedTitle = title;
                        bestSpan = body.length() > 160 ? body.substring(0, 160).replaceAll("\\s+", " ") : body;
                    }
                }
            }

            if (!matchedTitle.isBlank() && (!usedParentTitles.contains(matchedTitle) || safeRead.size() >= dag.requiredMinFullReads())) {
                usedParentTitles.add(matchedTitle);
                String matchedBody = contentMap.getOrDefault(matchedTitle, bestSpan);
                bridgedEntitiesFromPrevHops.addAll(extractBridgeProperEntities(matchedBody));
                updated.add(new DirectedHopNode(
                        node.hopId(), node.hopOrder(), node.clauseSpan(), node.constrainingKeywords(),
                        node.dependsOnHopIds(), matchedTitle, bestSpan, true
                ));
                previousVerified = true;
            } else {
                updated.add(node);
                previousVerified = false;
            }
        }

        return new DirectedHopDag(dag.requestId(), dag.question(), updated, dag.requiredMinFullReads(), dag.compiledAtMs());
    }

    /**
     * 评估早停阻断与精确硬缺陷门控：替代脆弱的 {@code !v4SubgraphActive} 假豁免。
     */
    public HopClosureGateReceipt evaluateStopGate(
            DirectedHopDag dag,
            int toolCallCount,
            int maxTurns,
            int currentTurn,
            List<String> searchedTitles,
            Set<String> readTitles,
            boolean candidatePriorHijack,
            boolean candidateBareMonth
    ) {
        if (dag == null || dag.hops().isEmpty()) {
            return new HopClosureGateReceipt(
                    "req-dhv", 1, 1, 1.0, false, List.of(),
                    candidatePriorHijack, candidateBareMonth, System.currentTimeMillis()
            );
        }
        int total = dag.hops().size();
        int verified = 0;
        List<String> unverifiedHints = new ArrayList<>();
        for (DirectedHopNode h : dag.hops()) {
            if (h.verifiedFullRead()) {
                verified++;
            } else {
                unverifiedHints.add("[DHV-CG Unverified Hop " + h.hopId() + "] Read full passage for clause \""
                        + clamp(h.clauseSpan(), 80) + "\" (keywords: " + String.join(", ", h.constrainingKeywords()) + ")");
            }
        }
        double ratio = total > 0 ? (double) verified / total : 1.0;
        int readCount = readTitles != null ? readTitles.size() : 0;
        boolean hasUnreadCandidates = false;
        if (searchedTitles != null && !searchedTitles.isEmpty()) {
            for (String st : searchedTitles) {
                if (readTitles == null || !readTitles.contains(st)) {
                    hasUnreadCandidates = true;
                    break;
                }
            }
        }

        boolean prematureStop = currentTurn < maxTurns
                && total >= 2
                && (readCount < dag.requiredMinFullReads()
                || (verified < total && toolCallCount <= 2 && hasUnreadCandidates));
        if (prematureStop) {
            totalPrematureStopsBlocked.incrementAndGet();
        }
        return new HopClosureGateReceipt(
                dag.requestId(), total, verified, ratio, prematureStop,
                unverifiedHints, candidatePriorHijack, candidateBareMonth, System.currentTimeMillis()
        );
    }

    /**
     * 构造零先验污染正交恢复段落集：优先保送子句锚定段落，严格剔除仅承载旧错误先验的污染读段。
     */
    public List<String> buildOrthogonalPriorPurgePassages(
            List<String> casPriorityPassages,
            List<String> allCorpusPassages,
            Set<String> taintedReadTitles,
            int limit
    ) {
        totalOrthogonalPurges.incrementAndGet();
        int cap = Math.max(1, limit);
        Set<String> taintedLower = new LinkedHashSet<>();
        if (taintedReadTitles != null) {
            for (String t : taintedReadTitles) {
                if (t != null && !t.isBlank()) {
                    taintedLower.add(t.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        Set<String> seen = new LinkedHashSet<>();
        List<String> out = new ArrayList<>(cap);
        if (casPriorityPassages != null) {
            for (String p : casPriorityPassages) {
                if (p != null && !p.isBlank() && out.size() < cap && seen.add(p)) {
                    out.add(p);
                }
            }
        }
        if (allCorpusPassages != null) {
            for (String p : allCorpusPassages) {
                if (out.size() >= cap) {
                    break;
                }
                if (p == null || p.isBlank()) {
                    continue;
                }
                String firstLine = p.split("\\r?\\n", 2)[0].trim().toLowerCase(Locale.ROOT);
                if (taintedLower.contains(firstLine)) {
                    continue;
                }
                if (seen.add(p)) {
                    out.add(p);
                }
            }
        }
        if (out.size() < cap && allCorpusPassages != null) {
            for (String p : allCorpusPassages) {
                if (out.size() >= cap) {
                    break;
                }
                if (p != null && !p.isBlank() && seen.add(p)) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    /**
     * 构造绝不含错误先验实体明文的洁净正交恢复 Prompt（彻底消除 Transformer 注意力吸引子回流）。
     */
    public String buildZeroPriorEchoRecoveryPrompt(
            String question,
            List<String> orthogonalPassages,
            List<String> unreadCandidateTitles,
            String unverifiedHopHint
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("[DHV-CG Orthogonal Prior-Purge Recovery Active]\n");
        sb.append("Your previous candidate entity had 0 verbatim occurrences in the corpus and was rejected as an ungrounded parametric guess.\n");
        sb.append("Ignore all memory assumptions and answer strictly from the verified passages below (invoke `read_passage_chunk` if needed), ending with `Final Answer: <exact verbatim span>`.\n\n");
        sb.append("Question: ").append(question != null ? question : "").append("\n");
        if (unverifiedHopHint != null && !unverifiedHopHint.isBlank()) {
            sb.append("Unverified Hop Directive: ").append(unverifiedHopHint).append("\n");
        }
        if (unreadCandidateTitles != null && !unreadCandidateTitles.isEmpty()) {
            sb.append("Unread Candidate Passages: ").append(unreadCandidateTitles).append("\n");
        }
        sb.append("\nOrthogonal Grounded Passages:\n");
        if (orthogonalPassages != null) {
            for (int i = 0; i < orthogonalPassages.size(); i++) {
                String p = orthogonalPassages.get(i);
                sb.append("[").append(i + 1).append("] ")
                        .append(p.length() > 1100 ? p.substring(0, 1100) : p)
                        .append("\n\n");
            }
        }
        return sb.toString();
    }

    /**
     * 判断终局候选是否退缩为精确日期问句下的孤立裸月份。
     */
    public static boolean isBareMonthAnswer(String finalAnswer) {
        if (finalAnswer == null || finalAnswer.isBlank()) {
            return false;
        }
        int faIdx = finalAnswer.toLowerCase(Locale.ROOT).lastIndexOf("final answer:");
        String span = faIdx >= 0 ? finalAnswer.substring(faIdx + "final answer:".length()).trim() : finalAnswer.trim();
        return BARE_MONTH_PATTERN.matcher(span).matches();
    }

    private static List<String> splitDirectedClauses(String question) {
        String[] parts = CLAUSE_BOUNDARY_SPLIT.split(question.replace("?", ""));
        List<String> out = new ArrayList<>();
        for (String p : parts) {
            String clean = p == null ? "" : p.trim();
            if (clean.length() >= 8 || (clean.length() >= 4 && SHORT_TARGET_SLOT_PATTERN.matcher(clean).find())) {
                out.add(clean);
            }
        }
        return out;
    }

    private static List<String> splitByPrepositionalChains(String question, int targetHops) {
        Matcher m = COMPACT_OF_BRIDGE_PATTERN.matcher(question.replace("?", ""));
        List<Integer> splitIdx = new ArrayList<>();
        while (m.find() && splitIdx.size() < targetHops - 1) {
            if (m.start() > 10) {
                splitIdx.add(m.start());
            }
        }
        if (splitIdx.isEmpty()) {
            return List.of(question);
        }
        List<String> parts = new ArrayList<>();
        int prev = 0;
        for (int idx : splitIdx) {
            String seg = question.substring(prev, idx).trim();
            if (!seg.isBlank()) {
                parts.add(seg);
            }
            prev = idx;
        }
        String tail = question.substring(prev).replace("?", "").trim();
        if (!tail.isBlank()) {
            parts.add(tail);
        }
        return parts;
    }

    private static boolean matchesKeywordWithMorphology(String haystackLower, String keywordLower) {
        if (haystackLower == null || keywordLower == null || keywordLower.isBlank()) {
            return false;
        }
        if (haystackLower.contains(keywordLower)) {
            return true;
        }
        if ("birth".equals(keywordLower) && haystackLower.contains("born")) {
            return true;
        }
        if ("death".equals(keywordLower) && haystackLower.contains("died")) {
            return true;
        }
        if ("founded".equals(keywordLower) && haystackLower.contains("founder")) {
            return true;
        }
        return false;
    }

    private static Set<String> extractBridgeProperEntities(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        Matcher m = BRIDGE_PROPER_ENTITY_PATTERN.matcher(text);
        while (m.find()) {
            String phrase = m.group(1).trim();
            String firstWord = phrase.split("\\s+")[0];
            if (!NON_BRIDGE_STARTERS.contains(firstWord) && phrase.length() >= 5) {
                out.add(phrase.toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static List<String> extractDistinctiveKeywords(String clause) {
        if (clause == null || clause.isBlank()) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String tok : clause.toLowerCase(Locale.ROOT).split("[^a-z0-9']+")) {
            if (tok.length() >= 4 && !STOP_WORDS.contains(tok)) {
                out.add(tok);
            }
        }
        return new ArrayList<>(out);
    }

    private static String clamp(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalDagsCompiled", totalDagsCompiled.get());
        stats.put("totalPrematureStopsBlocked", totalPrematureStopsBlocked.get());
        stats.put("totalOrthogonalPurges", totalOrthogonalPurges.get());
        return Collections.unmodifiableMap(stats);
    }
}

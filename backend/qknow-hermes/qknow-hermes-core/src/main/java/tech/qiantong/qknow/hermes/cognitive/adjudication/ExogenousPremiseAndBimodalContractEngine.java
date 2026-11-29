package tech.qiantong.qknow.hermes.cognitive.adjudication;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import tech.qiantong.qknow.hermes.tool.codeact.VerifiedCodeActReceipt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v12 (Phase 17.1, EPB-TA) 外生前提常数绑定与双峰答复契约引擎（定理 17.1）。
 * <p>
 * 解决表格与多子项算术场景中的两类结构绑定断层：
 * <ol>
 *     <li><b>外生假设常数不可覆写不变式</b>：抽取 {@code If/Assume/Suppose/Given ... is/equals C} 形式的外生常数，
 *         在 Turn-0 Append-Only 注入绑定约束并在 CodeAct 执行后校验代码是否真实使用该常数而非用列均值覆盖；</li>
 *     <li><b>双峰最小充分答复契约</b>：针对 {@code CausalAnalysis}、{@code DescriptiveAnalysis}、无百分号列的
 *         raw-vs-share 量纲冲突以及 {@code in total} 分项时长加总，防止单峰极简标量模板造成的过压缩失配。</li>
 * </ol>
 * </p>
 */
public class ExogenousPremiseAndBimodalContractEngine {

    private static final Pattern EXOGENOUS_CONST_PATTERN = Pattern.compile(
            "(?i)\\b(if|assuming|assume|suppose|given\\s+that|given)\\s+(?:the\\s+)?([^,.?!]{3,120}?)\\s+(?:is|equals|=|were)\\s+([+-]?\\d+(?:,\\d{3})*(?:\\.\\d+)?%?)"
    );
    private static final Pattern CAUSAL_VERB_PATTERN = Pattern.compile(
            "(?i)\\b(?:cause|causes|caused|causally|lead\\s+to|leads\\s+to|result\\s+in|results\\s+in)\\b"
    );
    private static final Pattern BOOLEAN_START_PATTERN = Pattern.compile(
            "(?i)^(?:does|do|did|is|are|was|were|can|could|will|would|has|have)\\b"
    );
    private static final Pattern DESCRIPTIVE_TABLE_PATTERN = Pattern.compile(
            "(?i)\\b(?:describe\\s+the\\s+structure|highlight\\s+the\\s+(?:main|key)\\s+columns|key\\s+insights\\s+into|overview\\s+of\\s+the\\s+table|summarize\\s+the\\s+table)\\b"
    );
    private static final Pattern DURATION_TOTAL_PATTERN = Pattern.compile(
            "(?i)\\bhow\\s+many\\s+(days?|weeks?|months?|years?|hours?)\\s+(?:in\\s+total|total|altogether)\\b"
    );
    private static final Pattern QUOTED_ITEM_PATTERN = Pattern.compile("['\"]([^'\"]{3,60})['\"]");
    private static final Pattern COLUMN_MEAN_AGG_PATTERN = Pattern.compile(
            "(?i)(?:statistics\\.mean\\s*\\(|\\.mean\\s*\\(|\\bsum\\s*\\([^)]+\\)\\s*/\\s*len\\s*\\()"
    );

    public enum BimodalAnswerArchetype {
        STANDARD_QUANTITATIVE,
        CAUSAL_BOOLEAN_WITH_STAT,
        DESCRIPTIVE_STRUCTURE_BRIEF,
        ADDITIVE_ITEMIZED_TOTAL,
        AMBIGUOUS_RAW_VS_SHARE_CHANGE
    }

    public record ExogenousConstantBinding(
            String variableDescription,
            String rawNumericToken,
            double numericValue,
            String triggerPhrase
    ) {
        public ExogenousConstantBinding {
            variableDescription = variableDescription != null ? variableDescription.trim() : "";
            rawNumericToken = rawNumericToken != null ? rawNumericToken.trim() : "";
            triggerPhrase = triggerPhrase != null ? triggerPhrase.trim() : "";
        }
    }

    public record BimodalTabularContractReceipt(
            String requestId,
            BimodalAnswerArchetype archetype,
            List<ExogenousConstantBinding> exogenousBindings,
            boolean rawVsShareDimensionConflict,
            String turn0AppendOnlyDirective,
            long compiledAtMs
    ) {
        public BimodalTabularContractReceipt {
            requestId = requestId != null ? requestId : "";
            archetype = Objects.requireNonNullElse(archetype, BimodalAnswerArchetype.STANDARD_QUANTITATIVE);
            exogenousBindings = List.copyOf(Objects.requireNonNullElse(exogenousBindings, List.of()));
            turn0AppendOnlyDirective = turn0AppendOnlyDirective != null ? turn0AppendOnlyDirective : "";
        }
    }

    public record ExogenousPremiseAuditReceipt(
            String requestId,
            List<ExogenousConstantBinding> bindings,
            boolean constantFoundInCodeAct,
            boolean columnAggregateOverwriteRisk,
            boolean hardDefectTriggered,
            String correctiveDirective,
            long auditedAtMs
    ) {
        public ExogenousPremiseAuditReceipt {
            requestId = requestId != null ? requestId : "";
            bindings = List.copyOf(Objects.requireNonNullElse(bindings, List.of()));
            correctiveDirective = correctiveDirective != null ? correctiveDirective : "";
        }
    }

    private final AtomicLong totalCompilations = new AtomicLong(0L);
    private final AtomicLong totalExogenousBindingsDetected = new AtomicLong(0L);
    private final AtomicLong totalOverwriteBlocks = new AtomicLong(0L);

    /**
     * 判断表格列头是否显式包含百分比/占比/比率语义列。
     */
    public static boolean hasExplicitPercentColumn(String tableJson) {
        if (tableJson == null || tableJson.isBlank()) {
            return false;
        }
        List<String> columns = extractTableColumns(tableJson);
        return columns.stream().anyMatch(c -> {
            String lc = c.toLowerCase(Locale.ROOT);
            return lc.contains("%") || lc.contains("percent") || lc.contains("share") || lc.contains("rate");
        });
    }

    /**
     * 抽取问句中全部外生条件常数绑定（如 "If the average ... is 300"）。
     */
    public List<ExogenousConstantBinding> extractExogenousBindings(String question) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        List<ExogenousConstantBinding> list = new ArrayList<>();
        Matcher m = EXOGENOUS_CONST_PATTERN.matcher(question);
        while (m.find()) {
            String trigger = m.group(1);
            String varDesc = m.group(2).trim();
            String rawToken = m.group(3).trim();
            String numClean = rawToken.replace(",", "").replace("%", "");
            try {
                double val = Double.parseDouble(numClean);
                list.add(new ExogenousConstantBinding(varDesc, rawToken, val, trigger));
            } catch (NumberFormatException ignored) {
            }
        }
        return Collections.unmodifiableList(list);
    }

    /**
     * Turn-0 零 LLM 编译外生前提与双峰答复契约（仅用于 UserMessage Append-Only 动态后缀）。
     */
    public BimodalTabularContractReceipt compileTurn0BimodalContract(
            String requestId,
            String question,
            String tableJson
    ) {
        return compileTurn0BimodalContract(requestId, question, tableJson, false);
    }

    /**
     * Phase 19.3 (SU-FVA) 扩展重载：引入物理列纲单位封闭解析与复合脏单元格清洗指导（定理 19.3）。
     */
    public BimodalTabularContractReceipt compileTurn0BimodalContract(
            String requestId,
            String question,
            String tableJson,
            boolean schemaUnitFidelityEnabled
    ) {
        totalCompilations.incrementAndGet();
        String safeReq = requestId != null ? requestId : "req-epb";
        String safeQ = question != null ? question.trim() : "";
        String lowerQ = safeQ.toLowerCase(Locale.ROOT);
        boolean hasTable = tableJson != null && !tableJson.isBlank();

        List<ExogenousConstantBinding> bindings = hasTable ? extractExogenousBindings(safeQ) : List.of();
        if (!bindings.isEmpty()) {
            totalExogenousBindingsDetected.addAndGet(bindings.size());
        }

        TypedTableSchemaUnitAnalyzer.TableSchemaUnitReport schemaReport = (schemaUnitFidelityEnabled && hasTable)
                ? new TypedTableSchemaUnitAnalyzer().analyzeTableJson(tableJson)
                : null;

        boolean tableHasPercentCol = schemaReport != null
                ? schemaReport.hasAnyPercentOrShareColumn()
                : hasExplicitPercentColumn(tableJson);
        boolean rawVsShareConflict = hasTable && !tableHasPercentCol
                && (lowerQ.contains("share change") || lowerQ.contains("seat share")
                || (lowerQ.contains("change") && lowerQ.contains("from ") && lowerQ.contains(" to ")));

        BimodalAnswerArchetype archetype = BimodalAnswerArchetype.STANDARD_QUANTITATIVE;
        if (hasTable && BOOLEAN_START_PATTERN.matcher(lowerQ).find() && CAUSAL_VERB_PATTERN.matcher(lowerQ).find()) {
            archetype = BimodalAnswerArchetype.CAUSAL_BOOLEAN_WITH_STAT;
        } else if (hasTable && DESCRIPTIVE_TABLE_PATTERN.matcher(lowerQ).find()) {
            archetype = BimodalAnswerArchetype.DESCRIPTIVE_STRUCTURE_BRIEF;
        } else if (isAdditiveItemizedTotalQuery(safeQ)) {
            archetype = BimodalAnswerArchetype.ADDITIVE_ITEMIZED_TOTAL;
        } else if (rawVsShareConflict) {
            archetype = BimodalAnswerArchetype.AMBIGUOUS_RAW_VS_SHARE_CHANGE;
        }

        List<String> directiveParts = new ArrayList<>();
        if (!bindings.isEmpty()) {
            List<String> desc = new ArrayList<>(bindings.size());
            for (ExogenousConstantBinding b : bindings) {
                desc.add("\"" + b.variableDescription() + "\" = " + b.rawNumericToken());
            }
            directiveParts.add("[EPB Exogenous Premise Lock] The question explicitly stipulates given constant(s): "
                    + String.join("; ", desc) + ". You MUST hard-bind this given constant directly in your Python code "
                    + "(do NOT recompute or overwrite it using table column mean/average). Compute the answer relative to the given constant.");
        }

        switch (archetype) {
            case CAUSAL_BOOLEAN_WITH_STAT -> directiveParts.add(
                    "[EPB Causal-Boolean Bimodal Contract] This is a CausalAnalysis yes/no question. Compute Pearson r in Python, "
                            + "then emit a single-line `Final Answer: No, the correlation coefficient of <r> indicates that ...` "
                            + "(or `Yes, ...` if strongly supported). NEVER drop the leading Yes/No or the causal conclusion sentence."
            );
            case DESCRIPTIVE_STRUCTURE_BRIEF -> directiveParts.add(
                    "[EPB Descriptive-Structure Contract] Summarize the table purpose, key column schema, and core high-level distribution "
                            + "in 1-2 concise plain-prose sentences on ONE `Final Answer:` line; omit unrequested raw percentages, ratios, or medians."
            );
            case ADDITIVE_ITEMIZED_TOTAL -> directiveParts.add(
                    "[EPB Itemized Additive Total Contract] Sum each queried item deterministically from user evidence and emit ONE concise single-line itemized breakdown ending with the total and unit (format: `<d1> <unit> for '<item1>', <d2> <unit> for '<item2>', ..., so a total of <sum> <unit>.`)."
            );
            case AMBIGUOUS_RAW_VS_SHARE_CHANGE -> {
                boolean explicitPctPointsRequested = lowerQ.contains("percentage point") || lowerQ.contains("%");
                if (schemaReport != null && schemaReport.pureRawCountNumericSchema() && !explicitPctPointsRequested) {
                    directiveParts.add(
                            "[SU-FVA Schema-Unit Closure Contract] All numeric columns in this table store raw integer counts with ZERO `%`/share columns, "
                                    + "and no explicit percentage-point denominator is supplied. Clean annotated cells (e.g., `18 (label)` -> 18, `–`/`—` -> missing/0), "
                                    + "exclude any summary Total row, and answer with the exact signed raw-unit column difference (`period_2 - period_1`) "
                                    + "matching the table's native cell units rather than inventing an ungrounded percentage denominator."
                    );
                } else {
                    directiveParts.add(
                            "[EPB Dimension Consistency Note] Table columns contain raw counts without any explicit `%` or share column. "
                                    + "Inspect whether the target metric asks for raw table-cell difference or computed percentage-point share difference cleanly in Python."
                    );
                }
            }
            default -> {
            }
        }
        if (schemaReport != null && !schemaReport.schemaUnitSummaryDirective().isBlank()) {
            directiveParts.add("[SU-FVA Table Parsing Note] " + schemaReport.schemaUnitSummaryDirective());
        }

        String joined = String.join("\n", directiveParts);
        return new BimodalTabularContractReceipt(
                safeReq,
                archetype,
                bindings,
                rawVsShareConflict,
                joined,
                System.currentTimeMillis()
        );
    }

    /**
     * 在 Python CodeAct 执行后校验外生常数是否真正在代码中落地且未被列均值覆写。
     */
    public ExogenousPremiseAuditReceipt auditCodeActExogenousBinding(
            String requestId,
            List<ExogenousConstantBinding> bindings,
            String pythonCode,
            VerifiedCodeActReceipt receipt
    ) {
        String safeReq = requestId != null ? requestId : "req-epb-audit";
        if (bindings == null || bindings.isEmpty()) {
            return new ExogenousPremiseAuditReceipt(
                    safeReq, List.of(), true, false, false, "", System.currentTimeMillis()
            );
        }
        String codeNoComments = stripPythonComments(pythonCode != null ? pythonCode : "");
        boolean allFound = true;
        List<String> missingTokens = new ArrayList<>();
        for (ExogenousConstantBinding b : bindings) {
            if (!containsNumericLiteral(codeNoComments, b)) {
                allFound = false;
                missingTokens.add(b.rawNumericToken() + " (" + b.variableDescription() + ")");
            }
        }
        boolean usesMeanAgg = COLUMN_MEAN_AGG_PATTERN.matcher(codeNoComments).find();
        boolean hardDefect = !allFound || (receipt == null || !receipt.isSuccess());
        String directive = "";
        if (!allFound) {
            totalOverwriteBlocks.incrementAndGet();
            directive = "[EPB_EXOGENOUS_CONSTANT_OVERWRITTEN] Your Python computation omitted the exogenous given constant(s) ["
                    + String.join(", ", missingTokens) + "]"
                    + (usesMeanAgg ? " and computed a column mean/average instead" : "")
                    + ". Re-run `execute_verified_codeact` binding the exact exogenous constant(s) directly.";
        }
        return new ExogenousPremiseAuditReceipt(
                safeReq, bindings, allFound, usesMeanAgg && !allFound, hardDefect, directive, System.currentTimeMillis()
        );
    }

    private static boolean isAdditiveItemizedTotalQuery(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        if (!DURATION_TOTAL_PATTERN.matcher(question).find()) {
            return false;
        }
        Matcher qm = QUOTED_ITEM_PATTERN.matcher(question);
        int quotedCount = 0;
        while (qm.find()) {
            quotedCount++;
        }
        return quotedCount >= 2 || question.toLowerCase(Locale.ROOT).contains(" and ");
    }

    private static boolean containsNumericLiteral(String code, ExogenousConstantBinding b) {
        if (code == null || code.isBlank()) {
            return false;
        }
        List<String> candidates = new ArrayList<>();
        String cleanRaw = b.rawNumericToken().replace(",", "").replace("%", "").trim();
        candidates.add(cleanRaw);
        double v = b.numericValue();
        if (Math.abs(v - Math.rint(v)) < 1e-9) {
            candidates.add(String.valueOf((long) Math.rint(v)));
            candidates.add(String.valueOf((long) Math.rint(v)) + ".0");
        }
        if (b.rawNumericToken().endsWith("%")) {
            candidates.add(String.valueOf(v / 100.0));
        }
        for (String lit : candidates) {
            Pattern p = Pattern.compile("(?<![0-9_.])" + Pattern.quote(lit) + "(?![0-9_])");
            if (p.matcher(code).find()) {
                return true;
            }
        }
        return false;
    }

    private static String stripPythonComments(String code) {
        StringBuilder sb = new StringBuilder(code.length());
        for (String line : code.split("\\r?\\n")) {
            int hashIdx = line.indexOf('#');
            sb.append(hashIdx >= 0 ? line.substring(0, hashIdx) : line).append('\n');
        }
        return sb.toString();
    }

    private static List<String> extractTableColumns(String tableJson) {
        try {
            JSONObject obj = JSON.parseObject(tableJson);
            if (obj == null) {
                return List.of();
            }
            JSONArray cols = obj.getJSONArray("columns");
            if (cols == null) {
                return List.of();
            }
            List<String> out = new ArrayList<>(cols.size());
            for (int i = 0; i < cols.size(); i++) {
                String c = cols.getString(i);
                if (c != null && !c.isBlank()) {
                    out.add(c.trim());
                }
            }
            return out;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    public Map<String, Object> getTelemetryStats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalCompilations", totalCompilations.get());
        stats.put("totalExogenousBindingsDetected", totalExogenousBindingsDetected.get());
        stats.put("totalOverwriteBlocks", totalOverwriteBlocks.get());
        return Collections.unmodifiableMap(stats);
    }
}

package tech.qiantong.qknow.hermes.cognitive.adjudication;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * H-NSCDS v14 (Phase 19.3, SU-FVA) 确定性表格列纲量纲解析器与复合脏单元格规范化器（定理 19.3）。
 * <p>
 * 彻底根除 TAT-QA / Chain-of-Table / NormTab 开源实现中暴露的三类解析缺陷：
 * <ol>
 *     <li><b>会计千分位括号负数翻正</b>：完整识别 {@code "(1,234)"} / {@code "($12,500.5)"} 为负值；</li>
 *     <li><b>复合带注数字单元格盲拼或整列退化</b>：将 {@code "18 (Mensheviks)"} 拆解为 {@code primaryNumericValue=18.0} 与 {@code annotationNote="Mensheviks"}，严禁拼接成 {@code 181917}；</li>
 *     <li><b>Unicode 破折号与表头物理量纲损毁</b>：识别 {@code "–"} (U+2013) / {@code "—"} (U+2014) 为缺失符，完整保留表头物理量纲元数据并隔离末行汇总行。</li>
 * </ol>
 * </p>
 */
public class TypedTableSchemaUnitAnalyzer {

    private static final Pattern ACCOUNTING_NEG_PATTERN = Pattern.compile(
            "^\\(\\s*[$€£¥]?([\\d,]+(?:\\.\\d+)?)\\s*\\)$"
    );
    private static final Pattern COMPOSITE_NOTE_NUM_PATTERN = Pattern.compile(
            "^[$€£¥]?([+-]?\\d+(?:,\\d{3})*(?:\\.\\d+)?)\\s*\\(([^)]{1,60})\\)$"
    );
    private static final Pattern PERCENT_PATTERN = Pattern.compile(
            "^([+-]?\\d+(?:,\\d{3})*(?:\\.\\d+)?)\\s*%$"
    );
    private static final Pattern PURE_NUM_PATTERN = Pattern.compile(
            "^[$€£¥]?([+-]?\\d+(?:,\\d{3})*(?:\\.\\d+)?)$"
    );

    public enum CellKind {
        PURE_NUMERIC,
        ACCOUNTING_NEGATIVE,
        COMPOSITE_NUMERIC_WITH_NOTE,
        PERCENTAGE,
        MISSING_DASH,
        TEXT
    }

    public enum ColumnDimensionKind {
        RAW_COUNT,
        PERCENT_OR_SHARE,
        CURRENCY,
        TEMPORAL_OR_YEAR,
        CONTINUOUS_MEASURE,
        TEXTUAL
    }

    public record TypedCell(
            String rawText,
            Double primaryNumericValue,
            String annotationNote,
            CellKind cellKind
    ) {
        public TypedCell {
            rawText = rawText != null ? rawText : "";
            annotationNote = annotationNote != null ? annotationNote : "";
            cellKind = Objects.requireNonNullElse(cellKind, CellKind.TEXT);
        }
    }

    public record ColumnUnitProfile(
            int columnIndex,
            String headerName,
            String unitSymbol,
            double scaleFactor,
            ColumnDimensionKind dimensionKind,
            int numericCellCount,
            int compositeCellCount,
            int missingDashCount
    ) {
        public ColumnUnitProfile {
            headerName = headerName != null ? headerName : "";
            unitSymbol = unitSymbol != null ? unitSymbol : "";
            dimensionKind = Objects.requireNonNullElse(dimensionKind, ColumnDimensionKind.TEXTUAL);
        }
    }

    public record TableSchemaUnitReport(
            List<ColumnUnitProfile> columnProfiles,
            boolean hasAnyPercentOrShareColumn,
            boolean hasSummaryTotalRow,
            int summaryRowIndex,
            boolean hasCompositeAnnotatedNumericCells,
            boolean pureRawCountNumericSchema,
            String schemaUnitSummaryDirective
    ) {
        public TableSchemaUnitReport {
            columnProfiles = List.copyOf(Objects.requireNonNullElse(columnProfiles, List.of()));
            schemaUnitSummaryDirective = schemaUnitSummaryDirective != null ? schemaUnitSummaryDirective : "";
        }
    }

    /**
     * 零副作用确定性解析单个单元格（完整覆盖千分位负数、复合附注数字、Unicode 破折号与百分比）。
     */
    public static TypedCell parseCell(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty() || "-".equals(s) || "\u2013".equals(s) || "\u2014".equals(s)
                || "n/a".equalsIgnoreCase(s) || "na".equalsIgnoreCase(s)) {
            return new TypedCell(s, null, "", CellKind.MISSING_DASH);
        }

        Matcher negM = ACCOUNTING_NEG_PATTERN.matcher(s);
        if (negM.matches()) {
            Double v = parseSafeDouble(negM.group(1));
            return new TypedCell(s, v != null ? -v : null, "", CellKind.ACCOUNTING_NEGATIVE);
        }

        Matcher compM = COMPOSITE_NOTE_NUM_PATTERN.matcher(s);
        if (compM.matches()) {
            Double v = parseSafeDouble(compM.group(1));
            return new TypedCell(s, v, compM.group(2).trim(), CellKind.COMPOSITE_NUMERIC_WITH_NOTE);
        }

        Matcher pctM = PERCENT_PATTERN.matcher(s);
        if (pctM.matches()) {
            Double v = parseSafeDouble(pctM.group(1));
            return new TypedCell(s, v, "%", CellKind.PERCENTAGE);
        }

        Matcher numM = PURE_NUM_PATTERN.matcher(s);
        if (numM.matches()) {
            Double v = parseSafeDouble(numM.group(1));
            return new TypedCell(s, v, "", CellKind.PURE_NUMERIC);
        }

        return new TypedCell(s, null, "", CellKind.TEXT);
    }

    /**
     * 分析 TableBench JSON 表格结构，提取物理列量纲剖面、复合脏单元格分布与末行汇总隔离状态。
     */
    public TableSchemaUnitReport analyzeTableJson(String tableJson) {
        if (tableJson == null || tableJson.isBlank()) {
            return new TableSchemaUnitReport(List.of(), false, false, -1, false, false, "");
        }
        try {
            JSONObject obj = JSON.parseObject(tableJson);
            if (obj == null) {
                return new TableSchemaUnitReport(List.of(), false, false, -1, false, false, "");
            }
            JSONArray colsArr = obj.getJSONArray("columns");
            JSONArray rowsArr = obj.getJSONArray("data");
            if (rowsArr == null) {
                rowsArr = obj.getJSONArray("rows");
            }
            if (colsArr == null || colsArr.isEmpty()) {
                return new TableSchemaUnitReport(List.of(), false, false, -1, false, false, "");
            }

            int colCount = colsArr.size();
            List<String> headers = new ArrayList<>(colCount);
            for (int c = 0; c < colCount; c++) {
                headers.add(String.valueOf(colsArr.get(c)));
            }

            List<List<String>> rows = new ArrayList<>();
            if (rowsArr != null) {
                for (int r = 0; r < rowsArr.size(); r++) {
                    JSONArray row = rowsArr.getJSONArray(r);
                    if (row != null) {
                        List<String> vals = new ArrayList<>(colCount);
                        for (int c = 0; c < colCount; c++) {
                            vals.add(c < row.size() && row.get(c) != null ? String.valueOf(row.get(c)) : "");
                        }
                        rows.add(vals);
                    }
                }
            }

            int summaryRowIdx = detectSummaryRowIndex(rows);
            boolean hasSummaryRow = summaryRowIdx >= 0;

            List<ColumnUnitProfile> profiles = new ArrayList<>(colCount);
            boolean anyPercentHeaderOrCell = false;
            boolean anyCompositeNumeric = false;
            int numericColCount = 0;
            int rawIntCountCols = 0;

            for (int c = 0; c < colCount; c++) {
                String h = headers.get(c);
                String lh = h.toLowerCase(Locale.ROOT);
                int numCnt = 0;
                int compCnt = 0;
                int dashCnt = 0;
                int pctCellCnt = 0;
                int fracCnt = 0;

                int dataRowsLimit = hasSummaryRow ? summaryRowIdx : rows.size();
                for (int r = 0; r < dataRowsLimit; r++) {
                    TypedCell tc = parseCell(rows.get(r).get(c));
                    if (tc.cellKind() == CellKind.MISSING_DASH) {
                        dashCnt++;
                    } else if (tc.cellKind() == CellKind.COMPOSITE_NUMERIC_WITH_NOTE) {
                        numCnt++;
                        compCnt++;
                        anyCompositeNumeric = true;
                    } else if (tc.cellKind() == CellKind.PERCENTAGE) {
                        numCnt++;
                        pctCellCnt++;
                    } else if (tc.primaryNumericValue() != null) {
                        numCnt++;
                        if (Math.abs(tc.primaryNumericValue() - Math.rint(tc.primaryNumericValue())) > 1e-6) {
                            fracCnt++;
                        }
                    }
                }

                String unitSym = "";
                double scale = 1.0;
                if (lh.contains("million")) {
                    unitSym = "million";
                    scale = 1_000_000.0;
                } else if (lh.contains("thousand")) {
                    unitSym = "thousand";
                    scale = 1_000.0;
                } else if (lh.contains("%") || lh.contains("percent") || lh.contains("share") || lh.contains("rate") || pctCellCnt > 0) {
                    unitSym = "%";
                    anyPercentHeaderOrCell = true;
                } else if (lh.contains("$") || lh.contains("usd") || lh.contains("revenue") || lh.contains("price")) {
                    unitSym = "$";
                }

                ColumnDimensionKind dimKind;
                if (numCnt == 0) {
                    dimKind = ColumnDimensionKind.TEXTUAL;
                } else if ("%".equals(unitSym)) {
                    dimKind = ColumnDimensionKind.PERCENT_OR_SHARE;
                    numericColCount++;
                } else if ("$".equals(unitSym)) {
                    dimKind = ColumnDimensionKind.CURRENCY;
                    numericColCount++;
                } else if (lh.contains("year") || lh.contains("season") || lh.equals("date")) {
                    dimKind = ColumnDimensionKind.TEMPORAL_OR_YEAR;
                    numericColCount++;
                } else if (fracCnt > 0) {
                    dimKind = ColumnDimensionKind.CONTINUOUS_MEASURE;
                    numericColCount++;
                } else {
                    dimKind = ColumnDimensionKind.RAW_COUNT;
                    numericColCount++;
                    rawIntCountCols++;
                }

                profiles.add(new ColumnUnitProfile(c, h, unitSym, scale, dimKind, numCnt, compCnt, dashCnt));
            }

            boolean pureRawCountSchema = !anyPercentHeaderOrCell && numericColCount >= 2 && rawIntCountCols >= 2;
            StringBuilder dir = new StringBuilder();
            if (anyCompositeNumeric) {
                dir.append("Composite cells like `18 (label)` hold leading numeric magnitude `18`; extract leading number cleanly via regex in Python instead of concatenating or dropping the row. ");
            }
            if (hasSummaryRow) {
                dir.append("Summary row at index ").append(summaryRowIdx)
                        .append(" (`").append(rows.get(summaryRowIdx).get(0)).append("`) contains pre-aggregated column totals; exclude it from row sums/rankings.");
            }

            return new TableSchemaUnitReport(
                    Collections.unmodifiableList(profiles),
                    anyPercentHeaderOrCell,
                    hasSummaryRow,
                    summaryRowIdx,
                    anyCompositeNumeric,
                    pureRawCountSchema,
                    dir.toString().trim()
            );
        } catch (Exception ignored) {
            return new TableSchemaUnitReport(List.of(), false, false, -1, false, false, "");
        }
    }

    private static int detectSummaryRowIndex(List<List<String>> rows) {
        if (rows == null || rows.isEmpty()) {
            return -1;
        }
        for (int r = rows.size() - 1; r >= Math.max(0, rows.size() - 2); r--) {
            List<String> row = rows.get(r);
            if (!row.isEmpty()) {
                String c0 = row.get(0).trim().toLowerCase(Locale.ROOT);
                if (c0.equals("total") || c0.equals("totals") || c0.equals("sum") || c0.equals("overall") || c0.startsWith("total ")) {
                    return r;
                }
            }
        }
        return -1;
    }

    private static Double parseSafeDouble(String token) {
        try {
            return Double.parseDouble(token.replace(",", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

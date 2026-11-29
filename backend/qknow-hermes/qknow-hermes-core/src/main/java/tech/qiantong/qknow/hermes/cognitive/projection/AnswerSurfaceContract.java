package tech.qiantong.qknow.hermes.cognitive.projection;

import java.util.List;
import java.util.Objects;

/**
 * FASAP 终局答案表层投影契约（Phase 13.2，定理 13.2）。
 * <p>
 * 面向问句类型精确约束终局 {@code Final Answer:} 的表层格式，防止正文推理正确却在收口投影时因冗余地址后缀、
 * 截断全称、丢失相关性统计值或全 {@code NONE} 零思考早停造成的精度坍缩。
 * </p>
 */
public record AnswerSurfaceContract(
        String question,
        SurfaceFormatMode surfaceMode,
        boolean forbidAddressOrParentheticalNoise,
        boolean requireFullTableCellVerbatim,
        boolean requireCorrelationCoefficientValue,
        boolean requireSignedOrAbsoluteDelta,
        boolean requireLabeledSubItems,
        boolean requireFinalThinkVerification,
        List<String> requiredLabelKeywords,
        List<String> tableFullCellDictionary,
        String requiredDurationUnit,
        boolean requiresRelativeAgoAdverb,
        List<String> questionKnownSubjects,
        List<String> exogenousConstants,
        boolean requiresItemizedSubWitnesses,
        boolean requiresExactCalendarDate
) {

    public enum SurfaceFormatMode {
        CONCISE_ENTITY,
        EXACT_NUMERIC,
        NUMERIC_WITH_PERCENT,
        NUMERIC_DELTA,
        CORRELATION_WITH_STAT,
        LABELED_MULTI_ITEM,
        BOOLEAN_YES_NO,
        SERIES_Y_REFERENCES,
        FREEFORM_BRIEF,
        CAUSAL_BOOLEAN_WITH_STAT,
        DESCRIPTIVE_STRUCTURE_BRIEF,
        ADDITIVE_ITEMIZED_TOTAL
    }

    /** 保持 Phase 13–15 10 参构造器 100% 向后兼容 */
    public AnswerSurfaceContract(
            String question,
            SurfaceFormatMode surfaceMode,
            boolean forbidAddressOrParentheticalNoise,
            boolean requireFullTableCellVerbatim,
            boolean requireCorrelationCoefficientValue,
            boolean requireSignedOrAbsoluteDelta,
            boolean requireLabeledSubItems,
            boolean requireFinalThinkVerification,
            List<String> requiredLabelKeywords,
            List<String> tableFullCellDictionary
    ) {
        this(
                question,
                surfaceMode,
                forbidAddressOrParentheticalNoise,
                requireFullTableCellVerbatim,
                requireCorrelationCoefficientValue,
                requireSignedOrAbsoluteDelta,
                requireLabeledSubItems,
                requireFinalThinkVerification,
                requiredLabelKeywords,
                tableFullCellDictionary,
                "",
                false,
                List.of(),
                List.of(),
                false,
                false
        );
    }

    /** 保持 Phase 16 13 参构造器 100% 向后兼容 */
    public AnswerSurfaceContract(
            String question,
            SurfaceFormatMode surfaceMode,
            boolean forbidAddressOrParentheticalNoise,
            boolean requireFullTableCellVerbatim,
            boolean requireCorrelationCoefficientValue,
            boolean requireSignedOrAbsoluteDelta,
            boolean requireLabeledSubItems,
            boolean requireFinalThinkVerification,
            List<String> requiredLabelKeywords,
            List<String> tableFullCellDictionary,
            String requiredDurationUnit,
            boolean requiresRelativeAgoAdverb,
            List<String> questionKnownSubjects
    ) {
        this(
                question,
                surfaceMode,
                forbidAddressOrParentheticalNoise,
                requireFullTableCellVerbatim,
                requireCorrelationCoefficientValue,
                requireSignedOrAbsoluteDelta,
                requireLabeledSubItems,
                requireFinalThinkVerification,
                requiredLabelKeywords,
                tableFullCellDictionary,
                requiredDurationUnit,
                requiresRelativeAgoAdverb,
                questionKnownSubjects,
                List.of(),
                false,
                false
        );
    }

    public AnswerSurfaceContract {
        question = question != null ? question.trim() : "";
        surfaceMode = Objects.requireNonNullElse(surfaceMode, SurfaceFormatMode.CONCISE_ENTITY);
        requiredLabelKeywords = List.copyOf(requiredLabelKeywords != null ? requiredLabelKeywords : List.of());
        tableFullCellDictionary = List.copyOf(tableFullCellDictionary != null ? tableFullCellDictionary : List.of());
        requiredDurationUnit = requiredDurationUnit != null ? requiredDurationUnit.trim() : "";
        questionKnownSubjects = List.copyOf(questionKnownSubjects != null ? questionKnownSubjects : List.of());
        exogenousConstants = List.copyOf(exogenousConstants != null ? exogenousConstants : List.of());
    }
}

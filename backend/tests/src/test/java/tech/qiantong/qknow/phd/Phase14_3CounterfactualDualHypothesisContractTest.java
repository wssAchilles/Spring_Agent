package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.adjudication.ConflictType;
import tech.qiantong.qknow.hermes.cognitive.adjudication.CorpusGroundingAudit;
import tech.qiantong.qknow.hermes.cognitive.adjudication.CounterfactualDualHypothesisAdjudicator;
import tech.qiantong.qknow.hermes.cognitive.adjudication.DualHypothesisAdjudicationReceipt;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 14.3 (CDHA) 表格双假设消歧、封闭语料先验劫持拦截与枚举闭环契约单测。
 */
class Phase14_3CounterfactualDualHypothesisContractTest {

    @Test
    void detectsTabularDenominatorAggregatorAndSeriesOrderConflictsAtTurn0() {
        CounterfactualDualHypothesisAdjudicator adjudicator = new CounterfactualDualHypothesisAdjudicator();

        // 1. 同源竞争分母冲突（MPs vs Total，对应 TABLEBENCH-17572696）
        String mpsTable = """
                {
                  "columns": ["State/Region Hluttaw", "Elected MPs", "Military MPs", "MPs", "Ethnic Minister", "Total"],
                  "data": [["Kayin State Hluttaw", "14", "6", "14", "9", "23"]]
                }
                """;
        DualHypothesisAdjudicationReceipt denomRec = adjudicator.detectTurn0TabularConflict(
                "tab-denom", "Which state/region has the highest proportion of Military MPs to total MPs?", mpsTable
        );
        assertTrue(denomRec.conflictTriggered());
        assertEquals(ConflictType.TABULAR_DENOMINATOR_OR_AGGREGATOR, denomRec.conflictType());
        assertTrue(denomRec.correctiveDirective().contains("MPs"));
        assertTrue(denomRec.correctiveDirective().contains("Total"));

        // 2. 复合聚合词冲突（total average viewership，对应 TABLEBENCH-9c3b3255）
        String tvTable = """
                {
                  "columns": ["Rank", "Show", "Average viewership"],
                  "data": [["1", "The Family Link", "33"], ["2", "Fathers and Sons", "32"]]
                }
                """;
        DualHypothesisAdjudicationReceipt aggRec = adjudicator.detectTurn0TabularConflict(
                "tab-agg", "What is the total average viewership of the top 5 TV shows?", tvTable
        );
        assertTrue(aggRec.conflictTriggered());
        assertTrue(aggRec.correctiveDirective().contains("SUM ('total')"));
    }

    @Test
    void interceptsParametricPriorHijackingWhenEntityHasZeroCorpusHitsAndGuardsEnumeration() {
        CounterfactualDualHypothesisAdjudicator adjudicator = new CounterfactualDualHypothesisAdjudicator();

        // 1. 参数先验劫持拦截（Blooming Grove, Ohio 在语料中 0 命中，对应 MUSIQUE-2hop__53175_548781）
        List<String> passages = List.of(
                "The Republican ascendancy of the 1920s began with the election of Calvin Coolidge who presided over the era.",
                "Calvin Coolidge was born in Plymouth Notch, Vermont on July 4, 1872."
        );
        CorpusGroundingAudit hijackAudit = adjudicator.auditClosedCorpusGrounding(
                "mh-prior",
                "Where was the president with whose election the republican ascendancy of the 1920's began born?",
                "The election was in 1920 by Harding.\n\nFinal Answer: Blooming Grove, Ohio",
                passages
        );
        assertEquals(0, hijackAudit.exactCorpusHits());
        assertTrue(hijackAudit.parametricPriorHijackDetected(), "全语料 0 命中的参数先验实体必须被确定性拦截");
        String hijackDirective = adjudicator.buildPriorHijackDirective(hijackAudit);
        assertTrue(hijackDirective.contains("CDHA FORBIDDEN UNGROUNDED CANDIDATE"), "必须包含强禁用标识");
        assertTrue(hijackDirective.contains("Blooming Grove, Ohio"), "必须显式点名禁止再次输出错误先验候选");
        assertTrue(hijackDirective.contains("Plymouth Notch") || hijackDirective.contains("Calvin Coolidge"),
                "必须附带高关键词重合的语料线索碎片");

        CorpusGroundingAudit validAudit = adjudicator.auditClosedCorpusGrounding(
                "mh-valid",
                "Where was the president born?",
                "Calvin Coolidge was born in Plymouth Notch.\n\nFinal Answer: Plymouth Notch",
                passages
        );
        assertTrue(validAudit.exactCorpusHits() >= 1);
        assertFalse(validAudit.parametricPriorHijackDetected());

        // 2. 长会话枚举未读相关会话闭环检测（对应 LONGMEM-gpt4_2f8be40d）
        DualHypothesisAdjudicationReceipt enumRec = adjudicator.auditTemporalEnumerationClosure(
                "enum-1",
                "How many weddings have I attended this year?",
                List.of("sess_01", "sess_02", "sess_03"),
                Map.of(
                        "sess_01", "Attended cousin Rachel and Mike wedding in May.",
                        "sess_02", "Bought coffee beans at a cafe.",
                        "sess_03", "Attended college friends Emily and Sarah wedding in August."
                ),
                Set.of("sess_01")
        );
        assertTrue(enumRec.conflictTriggered());
        assertEquals(ConflictType.TEMPORAL_ENUMERATION_WITNESS, enumRec.conflictType());
        assertTrue(enumRec.correctiveDirective().contains("sess_03"));
        assertFalse(enumRec.correctiveDirective().contains("sess_02"));
    }
}

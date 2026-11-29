package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.adjudication.CorpusGroundingAudit;
import tech.qiantong.qknow.hermes.cognitive.adjudication.CounterfactualDualHypothesisAdjudicator;
import tech.qiantong.qknow.hermes.cognitive.adjudication.ReversibleSymbolicEntitySubstitutor;
import tech.qiantong.qknow.hermes.cognitive.adjudication.SymbolicRestorationReceipt;
import tech.qiantong.qknow.hermes.cognitive.adjudication.SymbolicSubstitutionSession;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 15.2 (RSES-CDHA) 可逆符号置换双射恒等、反事实先验解耦及缩略词/复合实体接地契约单测。
 */
class Phase15_2ReversibleSymbolicCdhaContractTest {

    @Test
    void enforcesBijectiveLosslessRoundTripCanonicalOrderingAndJsonPreservation() {
        ReversibleSymbolicEntitySubstitutor rses = new ReversibleSymbolicEntitySubstitutor();

        String question = "Where was the president who won the 1924 election before Calvin Coolidge moved to Boston in {\"year\": 1924} born?";
        List<String> passages = List.of(
                "Calvin Coolidge won the 1924 Republican election and was born in Plymouth Notch, Vermont.",
                "University of South Carolina rivals Clemson Tigers while BBC and NBC broadcast coverage."
        );

        SymbolicSubstitutionSession s1 = rses.createBijectionSession("req-1", question, passages, "Blooming Grove, Ohio");
        SymbolicSubstitutionSession s2 = rses.createBijectionSession("req-2", question, passages, "Blooming Grove, Ohio");

        assertTrue(s1.roundTripSelfVerified(), "构造期往返恒等自检必须 100% 通过");
        assertEquals(s1.entityToSymbol(), s2.entityToSymbol(), "相同文档集必须产生规范确定性同一符号表");
        assertFalse(s1.forbiddenPriorSymbol().isBlank());

        String sample = "In 1924 Calvin Coolidge lived in Plymouth Notch while {\"year\": 1924} University of South Carolina aired on NBC and BBC.";
        String sym = rses.applyForwardSubstitution(s1, sample);
        assertFalse(sym.contains("Calvin Coolidge"), "前向置换应完全屏蔽真实专有名词以断开参数共振");
        assertTrue(sym.contains("1924"), "纯数字/年份必须完整保留");
        assertTrue(sym.contains("{\"year\": 1924}"), "JSON 键名与数字值不得被破坏");

        String inv = rses.applyInverseSubstitution(s1, sym);
        assertEquals(sample, inv, "严格可逆恒等律 pi^-1(pi(x)) == x 必须成立");
    }

    @Test
    void neutralizesParametricPriorHijackAndTightensAcronymAndCommaGroundingChecks() {
        ReversibleSymbolicEntitySubstitutor rses = new ReversibleSymbolicEntitySubstitutor();
        CounterfactualDualHypothesisAdjudicator cdha = new CounterfactualDualHypothesisAdjudicator();

        List<String> passages = List.of(
                "The 1924 United States presidential election began Republican dominance under Calvin Coolidge.",
                "Calvin Coolidge was born in Plymouth Notch, Vermont."
        );

        // 1. 强化逗号复合实体校验：若某段仅含逗号前半但完全不含州/国家后缀，阻止单边伪接地
        List<String> decoyPassages = List.of(
                "In Blooming Grove, Wisconsin farmers gathered every autumn.",
                "Calvin Coolidge was born in Plymouth Notch, Vermont."
        );
        CorpusGroundingAudit commaAudit = cdha.auditClosedCorpusGrounding(
                "comma-1",
                "Where was the president born?",
                "Final Answer: Blooming Grove, Ohio",
                decoyPassages
        );
        assertEquals(0, commaAudit.exactCorpusHits(), "同段缺失 Ohio 后缀时禁止放行 Blooming Grove, Wisconsin 伪接地");
        assertTrue(commaAudit.parametricPriorHijackDetected());

        // 2. 强化短全大写专有缩略词校验（如 BBC / NBC 不应因 length<4 被豁免）
        CorpusGroundingAudit acronymHijack = cdha.auditClosedCorpusGrounding(
                "acro-1",
                "Which network aired the documentary?",
                "Final Answer: CBS",
                List.of("The series was broadcast exclusively on NBC in 2019.")
        );
        assertEquals(0, acronymHijack.exactCorpusHits(), "未出现的 3 字母缩略词 CBS 必须被检测出 0 命中");
        assertTrue(acronymHijack.parametricPriorHijackDetected());

        // 3. RSES 反事实解耦符号还原闭环（从符号答案 __ENT_xx__ 还原为 Plymouth Notch）
        String q = "Where was the president born?";
        SymbolicSubstitutionSession session = rses.createBijectionSession("rses-ok", q, passages, "Blooming Grove, Ohio");
        String targetSymbol = session.entityToSymbol().get("Plymouth Notch");
        assertNotNull(targetSymbol);

        String prompt = rses.buildSymbolicCounterfactualPrompt(session, q, passages, "Blooming Grove, Ohio");
        assertTrue(prompt.contains("RSES-CDHA"));
        assertTrue(prompt.contains(session.forbiddenPriorSymbol()));

        SymbolicRestorationReceipt receipt = rses.restoreAndVerify(
                session,
                "Reasoning over symbolic graph yields " + targetSymbol + ".\n\nFinal Answer: " + targetSymbol,
                passages
        );
        assertTrue(receipt.restorationVerified());
        assertTrue(receipt.priorHijackNeutralized());
        assertTrue(receipt.restoredCorpusHits() >= 1);
        assertEquals(0, receipt.unknownSymbolCount());
        assertTrue(receipt.restoredNaturalAnswer().endsWith("Final Answer: Plymouth Notch"));

        // 若模型幻觉输出未注册符号，必须被闭集检验拦截
        SymbolicRestorationReceipt badReceipt = rses.restoreAndVerify(
                session, "Final Answer: __ENT_999__", passages
        );
        assertFalse(badReceipt.restorationVerified());
        assertEquals(1, badReceipt.unknownSymbolCount());

        Map<String, Object> stats = rses.getTelemetryStats();
        assertEquals(0L, ((Number) stats.get("roundTripInvariantViolations")).longValue());
        assertTrue(((Number) stats.get("priorHijacksNeutralized")).longValue() >= 1L);
    }
}

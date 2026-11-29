package tech.qiantong.qknow.phd;

import org.junit.jupiter.api.Test;
import tech.qiantong.qknow.hermes.cognitive.adjudication.ClauseAnchoredSlotAndPrecisionGuard;
import tech.qiantong.qknow.hermes.cognitive.adjudication.QuasiIdentifierClosureIsolator;
import tech.qiantong.qknow.hermes.cognitive.composition.SafeMonotonicCompositionArbiter;
import tech.qiantong.qknow.hermes.cognitive.projection.AnswerSurfaceContract;
import tech.qiantong.qknow.hermes.cognitive.projection.FormalAnswerProjectionEngine;
import tech.qiantong.qknow.hermes.cognitive.projection.FullEvidenceVault;
import tech.qiantong.qknow.hermes.cognitive.verification.QuestionRequirementSpec;
import tech.qiantong.qknow.hermes.cognitive.verification.QuestionRequirementSpecCompiler;
import tech.qiantong.qknow.hermes.memory.bitemporal.BiTemporalHippocampalGraphEngine;
import tech.qiantong.qknow.hermes.memory.hybrid.Bm25HypersphericalHybridIndex;
import tech.qiantong.qknow.hermes.memory.multihop.HypersphericalMultiHopPprWavefrontEngine;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 17.3 (H-NSCDS v12, CAS-PC) 子句触发短语锚定、3 槽配额、隐式无 as 主语-表语槽位与日期精度闭合单测。
 */
class Phase17_3ClauseAnchoredSlotPrecisionContractTest {

    @Test
    void anchorsEraRoleJointConstraintWhenLiteralBigramsZeroAndBoostsWavefront() {
        ClauseAnchoredSlotAndPrecisionGuard guard = new ClauseAnchoredSlotAndPrecisionGuard();
        String question = "In the 1920's presidential election during conservative ascendancy, which candidate lost the electoral vote?";
        List<String> titles = List.of(
                "Irrelevant Sports League",
                "1924 United States presidential election",
                "Cooking Recipes 1999"
        );
        List<String> contents = List.of(
                "The basketball league championship ended in June 1995 with two finalists.",
                "In the 1924 presidential election, the incumbent Republican president won while the challenger John Davis lost the electoral vote.",
                "Simple bread recipes collected in a cookbook."
        );

        var report = guard.anchorClauseTriggers("req-cas-1", question, titles, contents);
        assertFalse(report.eraRoleConstrainedTitles().isEmpty());
        assertEquals("1924 United States presidential election", report.eraRoleConstrainedTitles().get(0));

        // 校验 HypersphericalMultiHopPprWavefrontEngine 12 参重载优先提升该标题权重且不破坏 Zone-0
        HypersphericalMultiHopPprWavefrontEngine wavefrontEngine = new HypersphericalMultiHopPprWavefrontEngine();
        Bm25HypersphericalHybridIndex idx = new Bm25HypersphericalHybridIndex();
        List<HypersphericalMultiHopPprWavefrontEngine.WavefrontPassageDoc> docs = List.of(
                new HypersphericalMultiHopPprWavefrontEngine.WavefrontPassageDoc(titles.get(0), contents.get(0), null),
                new HypersphericalMultiHopPprWavefrontEngine.WavefrontPassageDoc(titles.get(1), contents.get(1), null),
                new HypersphericalMultiHopPprWavefrontEngine.WavefrontPassageDoc(titles.get(2), contents.get(2), null)
        );
        BiTemporalHippocampalGraphEngine hippo = new BiTemporalHippocampalGraphEngine();
        float[] qVec = new float[1024];
        qVec[0] = 1.0f;
        var bundle = wavefrontEngine.expandWavefront(
                "req-cas-1", question, qVec, docs, idx, hippo, "ZONE0_SYSTEM_PROMPT",
                System.currentTimeMillis(), 2, 2400, false, report.eraRoleConstrainedTitles()
        );
        assertTrue(bundle.receipt().zone0PrefixIntact());
        assertTrue(bundle.expandedTitles().contains("1924 United States presidential election"));
    }

    @Test
    void enforcesMaxThreeReadSlotsInQicQuotaSoClauseAnchoredEvidenceEntersPrompt() {
        QuasiIdentifierClosureIsolator isolator = new QuasiIdentifierClosureIsolator();
        List<String> fiveGarbageReads = List.of(
                "read sample one about unrelated river",
                "read sample two about unrelated bridge",
                "read sample three about unrelated harbor",
                "read sample four about unrelated railway",
                "read sample five about unrelated shipyard"
        );
        String targetAnchoredPassage = "anchored_evidence_slot: The Silver Crown treaty occurred on July 14, 1989.";
        List<String> extraRelevantPassages = List.of(
                "extra context one mentioning treaty history and diplomacy.",
                "extra context two discussing treaty dates and archives.",
                "extra context three examining treaty background notes.",
                "extra context four reviewing when treaty records appeared."
        );
        List<String> allPassages = new java.util.ArrayList<>(fiveGarbageReads);
        allPassages.add(targetAnchoredPassage);
        allPassages.addAll(extraRelevantPassages);

        String question = "When did the treaty occur?";
        var session = isolator.createClosureSession("req-quota", question, allPassages, "June", true);
        var bundle = isolator.buildIsolatedRecoveryUserPromptWithQuota(
                session, question, fiveGarbageReads, List.of(targetAnchoredPassage), allPassages, "June", 3
        );
        assertTrue(bundle.zeroPlaintextLeakageVerified());
        String symPrompt = bundle.isolatedUserPrompt();
        assertTrue(symPrompt.contains("anchored_evidence_slot"), "已读满 5 槽时配额守卫必须硬截断为 3 槽并保送子句锚定段落");
        assertFalse(symPrompt.contains("railway"), "第 4 个已读噪声段不得挤占槽位");
        assertFalse(symPrompt.contains("shipyard"), "第 5 个已读噪声段不得挤占槽位");
    }

    @Test
    void repairsImplicitNoAsNestedSlotEchoAndHandlesDatePrecisionClosureVsCompetition() {
        ClauseAnchoredSlotAndPrecisionGuard guard = new ClauseAnchoredSlotAndPrecisionGuard();
        FormalAnswerProjectionEngine fasapEngine = new FormalAnswerProjectionEngine();
        QuestionRequirementSpecCompiler specCompiler = new QuestionRequirementSpecCompiler();
        SafeMonotonicCompositionArbiter arbiter = new SafeMonotonicCompositionArbiter();

        // 1. 隐式无 as 双宾语主语回声槽位修复
        String nestedQ = "What did AlphaAgency name the country formerly known as MiddleLand?";
        AnswerSurfaceContract nestedContract = fasapEngine.compileContract(
                nestedQ, specCompiler.compile(nestedQ), null
        );
        FullEvidenceVault nestedVault = new FullEvidenceVault();
        nestedVault.recordCorpusPassages(List.of(
                "MiddleLand was renamed after 1990. AlphaAgency named the country The Silver Crown in its annual report."
        ));
        var nestedAudit = guard.auditNestedSlotAndDatePrecision(
                "req-nested",
                nestedContract,
                "In the text, AlphaAgency named MiddleLand.\nFinal Answer: MiddleLand",
                "MiddleLand is the country; AlphaAgency named the country The Silver Crown.",
                nestedVault
        );
        assertTrue(nestedAudit.implicitSubjectEchoDetected());
        assertEquals("The Silver Crown", nestedAudit.groundedPredicateReplacement());
        assertTrue(nestedAudit.defectCodes().contains("TGLAP_NESTED_SUBJECT_ECHO_REPAIRED"));
        var arb1 = arbiter.arbitrateSurfaceProjection(
                "req-nested", nestedQ, "MiddleLand", nestedAudit.groundedPredicateReplacement(),
                nestedAudit.defectCodes(), true
        );
        assertTrue(arb1.accepted());

        // 2a. 精确日期问句裸月份存在唯一完整日期 -> 确定性右向闭合
        String dateQ = "When was the Silver Treaty ratified?";
        AnswerSurfaceContract dateContract = fasapEngine.compileContract(
                dateQ, specCompiler.compile(dateQ), null
        );
        assertTrue(dateContract.requiresExactCalendarDate());
        FullEvidenceVault uniqueDateVault = new FullEvidenceVault();
        uniqueDateVault.recordCorpusPassages(List.of("The Silver Treaty was officially ratified on July 14, 1989."));
        var dateCloseAudit = guard.auditNestedSlotAndDatePrecision(
                "req-date-unique", dateContract, "Final Answer: July", "Ratified on July 14, 1989", uniqueDateVault
        );
        assertTrue(dateCloseAudit.coarseMonthDetected());
        assertEquals("July 14, 1989", dateCloseAudit.exactDateClosureReplacement());
        assertTrue(dateCloseAudit.defectCodes().contains("TGLAP_DATE_PRECISION_CLOSED"));

        // 2b. 多竞争年份并存 -> 拒绝臆测替换，抛出 ESCF_DATE_PRECISION_UNDER_SPECIFIED
        FullEvidenceVault competingVault = new FullEvidenceVault();
        competingVault.recordCorpusPassages(List.of(
                "First draft signed on July 14, 1989. Final Silver Treaty ratified on July 19, 1995."
        ));
        var competingAudit = guard.auditNestedSlotAndDatePrecision(
                "req-date-comp", dateContract, "Final Answer: July", "", competingVault
        );
        assertTrue(competingAudit.coarseMonthDetected());
        assertEquals("", competingAudit.exactDateClosureReplacement());
        assertEquals(2, competingAudit.competingFullDates().size());
        assertTrue(competingAudit.defectCodes().contains("ESCF_DATE_PRECISION_UNDER_SPECIFIED"));
        assertTrue(competingAudit.diagnosticDirective().contains("Candidate event contexts:"),
                "竞争日期存在时诊断提示必须附带各竞争日期上下文窗口摘要");
        assertTrue(competingAudit.diagnosticDirective().contains("When is ..."),
                "竞争日期存在时诊断提示必须包含现在时最新届消歧原则");
    }

    @Test
    void extendsEraRoleAnchoringWithSecondHopProperPhraseBridgeEntities() {
        ClauseAnchoredSlotAndPrecisionGuard guard = new ClauseAnchoredSlotAndPrecisionGuard();
        String question = "What is the birth place of the president with whose election the conservative ascendancy of the 1920's began?";
        List<String> titles = List.of(
                "Random Cookbook",
                "1924 Federal Presidential Election",
                "Maple Valley Town",
                "1800 Senate Race"
        );
        List<String> contents = List.of(
                "Contains traditional soup and pastry cooking steps.",
                "In the 1924 presidential election, incumbent President Marcus Vance won a decisive victory.",
                "Maple Valley is famous as the birthplace of President Marcus Vance.",
                "In 1800 a legislative vote took place in winter."
        );

        var report = guard.anchorClauseTriggers("req-2hop-bridge", question, titles, contents);
        assertTrue(report.eraRoleConstrainedTitles().contains("1924 Federal Presidential Election"));
        assertTrue(report.eraRoleConstrainedTitles().contains("Maple Valley Town"),
                "核心选举段提及二跳实体 Marcus Vance 时，含该桥接实体的第二跳段必须自动并入锚定标题");
    }
}

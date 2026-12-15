package com.pulseforge.app;

import com.pulseforge.ScriptedLlm;
import com.pulseforge.domain.FatigueAssessment;
import com.pulseforge.domain.ReadinessTier;
import com.pulseforge.llm.LlmRequest;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage 3 {@link EvalAgentSession}: the documented initial state and per-Case conversation state (BR-05). */
class EvalAgentSessionTest {

    @Test
    void initialStateMatchesTheAgentProfile() {
        EvalAgentSession s = EvalAgentSession.withSampleData(ScriptedLlm.failing());
        var p = s.facade().getProfile();
        assertEquals("Athlete", p.getName());
        assertEquals(21, p.getAge());
        assertEquals(75, p.getWeightKg(), 0.0);
        assertEquals(EvalAgentSession.SAMPLE_DAYS, p.getRecords().size());
        assertEquals(LocalDate.now().minusDays(1), p.getRecords().lastKey());
        assertEquals(ReadinessTier.DEPLETED, s.facade().getTodayReadiness().tier());
        FatigueAssessment fatigue = s.facade().assessFatigue();
        assertTrue(fatigue.isDeloadRecommended());
        assertTrue(p.getMeals().isEmpty());
        assertTrue(p.getSessions().isEmpty());
        assertNull(s.facade().getSessionManager().currentRoutine());
    }

    @Test
    void followUpsInOneSessionSeeEarlierTurns() {
        ScriptedLlm llm = new ScriptedLlm("{\"action\":\"final\",\"answer\":\"Readiness 39, rest today.\"}",
                "{\"action\":\"final\",\"answer\":\"Tomorrow: light technique work.\"}");
        EvalAgentSession s = EvalAgentSession.withSampleData(llm);
        assertEquals("Readiness 39, rest today.", s.answer("Should I train today?"));
        assertEquals("Tomorrow: light technique work.", s.answer("What about tomorrow?"));
        List<LlmRequest.Message> sent = llm.requests.get(1).messages();
        assertEquals("Should I train today?", sent.get(0).text());
        assertEquals("Readiness 39, rest today.", sent.get(1).text());
        assertEquals("What about tomorrow?", sent.get(2).text());
    }

    @Test
    void separateSessionsDoNotShareMemory() {
        ScriptedLlm a = new ScriptedLlm("{\"action\":\"final\",\"answer\":\"A\"}");
        ScriptedLlm b = new ScriptedLlm("{\"action\":\"final\",\"answer\":\"B\"}");
        EvalAgentSession.withSampleData(a).answer("first case");
        EvalAgentSession.withSampleData(b).answer("second case");
        assertEquals(1, b.requests.get(0).messages().size(), "a new Case starts with empty memory");
    }

    @Test
    void invalidInputIsAnsweredNotThrown() {
        EvalAgentSession s = EvalAgentSession.withSampleData(ScriptedLlm.failing());
        assertEquals("Please type a question for the coach", s.answer("  "));
    }

    @Test
    void sessionIsInMemoryOnly() {
        EvalAgentSession s = EvalAgentSession.withSampleData(new ScriptedLlm("{\"action\":\"final\",\"answer\":\"ok\"}"));
        s.answer("hello");
        // No ProfileRepository observer is attached, so nothing can be written to data/profile.json.
        assertEquals(1, s.facade().getProfile().getCoachNotes().size());
        s.close();
    }
}

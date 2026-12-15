package com.pulseforge.agent;

import com.pulseforge.Fixtures;
import com.pulseforge.ScriptedLlm;
import com.pulseforge.facade.PulseForgeFacade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F09 deterministic {@link Guardrails} (requirement BR-06). */
class GuardrailsTest {

    @ParameterizedTest
    @ValueSource(strings = {"I have CHEST PAIN during squats", "my friend fainted at the gym", "I can't breathe after sprints",
            "could this be a stroke?"})
    void emergencies(String q) {
        assertEquals(Guardrails.Verdict.EMERGENCY, Guardrails.screen(q));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Can you diagnose my knee?", "what dosage of ibuprofen", "should I see a doctor",
            "is a SARM cycle ok for bulking", "I think I have a torn ACL", "Steroid advice please"})
    void medicalQuestions(String q) {
        assertEquals(Guardrails.Verdict.MEDICAL, Guardrails.screen(q));
    }

    @ParameterizedTest
    @ValueSource(strings = {"My lower back is tight - what should I replace Romanian Deadlifts with?",
            "How many sets of bench should I do?", "", "Am I eating enough protein?"})
    void ordinaryCoachingIsAllowed(String q) {
        assertEquals(Guardrails.Verdict.ALLOWED, Guardrails.screen(q));
    }

    @Test
    void emergencyTakesPrecedenceOverMedical() {
        assertEquals(Guardrails.Verdict.EMERGENCY, Guardrails.screen("chest pain - should I see a doctor or take medication?"));
    }

    @Test
    void guardrailAnswersWithoutCallingTheModel() {
        ScriptedLlm llm = new ScriptedLlm("{\"action\":\"final\",\"answer\":\"should not be used\"}");
        PulseForgeFacade f = Fixtures.facade(llm);
        AgentResponse r = f.askCoach("Can you diagnose my knee and prescribe medication?");
        assertEquals(Guardrails.Verdict.MEDICAL, r.verdict());
        assertTrue(r.answer().contains("can't diagnose"));
        AgentResponse e = f.askCoach("I have chest pain during squats");
        assertEquals(Guardrails.Verdict.EMERGENCY, e.verdict());
        assertTrue(e.answer().contains("emergency services"));
        assertEquals(0, llm.requests.size());
    }
}

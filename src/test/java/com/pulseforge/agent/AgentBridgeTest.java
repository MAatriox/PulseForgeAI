package com.pulseforge.agent;

import com.pulseforge.Fixtures;
import com.pulseforge.ScriptedLlm;
import com.pulseforge.facade.PulseForgeFacade;
import com.pulseforge.llm.LlmRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F09 tool-using coach ({@link AgentBridge}, {@link ToolRegistry}, {@link CoachMemory}, {@link ToolInterceptor}). */
class AgentBridgeTest {

    private static String lastMessage(LlmRequest req) {
        return req.messages().get(req.messages().size() - 1).text();
    }

    @Test
    void callsToolsFeedsObservationsBackThenAnswers() {
        ScriptedLlm llm = new ScriptedLlm(
                "{\"action\":\"tool\",\"tool\":\"get_readiness\",\"args\":{},\"reason\":\"need recovery state\"}",
                "{\"action\":\"tool\",\"tool\":\"get_biometric_trend\",\"args\":{\"days\":3}}",
                "{\"action\":\"tool\",\"tool\":\"no_such_tool\",\"args\":{}}",
                "{\"action\":\"final\",\"answer\":\"Readiness is low - swap heavy squats for technique work.\"}");
        PulseForgeFacade f = Fixtures.fatiguedFacade(llm);
        AgentResponse r = f.askCoach("I only slept 5 hours - should I still hit heavy squats today?");
        assertEquals(List.of("get_readiness", "get_biometric_trend", "no_such_tool"), r.toolTrace());
        assertTrue(r.answer().contains("technique"));
        assertEquals(4, llm.requests.size());
        assertTrue(lastMessage(llm.requests.get(1)).startsWith("TOOL RESULT [get_readiness]"));
        assertTrue(lastMessage(llm.requests.get(1)).contains("Readiness"));
        assertEquals(3, lastMessage(llm.requests.get(2)).strip().split("\n").length - 1, "days arg honoured (minus the TOOL RESULT header)");
        assertTrue(lastMessage(llm.requests.get(3)).contains("unknown tool"), "unknown tools reported, not crashed on");
        assertTrue(llm.requests.get(0).systemPrompt().contains("get_energy_balance"), "tools advertised");
        assertTrue(llm.requests.get(0).jsonMode());
    }

    @Test
    void toolArgumentsAreClampedToTheirRange() {
        ScriptedLlm llm = new ScriptedLlm(
                "{\"action\":\"tool\",\"tool\":\"get_biometric_trend\",\"args\":{\"days\":500}}",
                "{\"action\":\"final\",\"answer\":\"ok\"}");
        Fixtures.fatiguedFacade(llm).askCoach("trend?");
        assertEquals(14, lastMessage(llm.requests.get(1)).strip().split("\n").length - 1, "days > 14 is clamped to 14 rows");
    }

    @Test
    void toolBudgetForcesAFinalAnswer() {
        String tool = "{\"action\":\"tool\",\"tool\":\"get_profile\",\"args\":{}}";
        ScriptedLlm llm = new ScriptedLlm(tool, tool, tool, tool, "{\"action\":\"tool\",\"tool\":\"get_profile\"}");
        AgentResponse r = Fixtures.facade(llm).askCoach("loop forever");
        assertEquals(AgentBridge.MAX_TOOL_STEPS, r.toolTrace().size());
        assertEquals(AgentBridge.MAX_TOOL_STEPS + 1, llm.requests.size());
        assertTrue(lastMessage(llm.requests.get(AgentBridge.MAX_TOOL_STEPS)).contains("Tool budget exhausted"));
    }

    @Test
    void nonJsonReplyIsTreatedAsTheFinalAnswerAndMemoryReplaysTurns() {
        ScriptedLlm llm = new ScriptedLlm("{\"action\":\"final\",\"answer\":\"First.\"}", "Plain text follow-up without JSON");
        PulseForgeFacade f = Fixtures.facade(llm);
        f.askCoach("first question");
        AgentResponse second = f.askCoach("and tomorrow?");
        assertEquals("Plain text follow-up without JSON", second.answer());
        List<LlmRequest.Message> sent = llm.requests.get(1).messages();
        assertEquals(3, sent.size(), "previous Q/A replayed before the new question");
        assertEquals("first question", sent.get(0).text());
        assertEquals("First.", sent.get(1).text());
        assertEquals(2, f.getProfile().getCoachNotes().size());
    }

    @Test
    void memoryKeepsOnlyTheLastSixTurns() {
        CoachMemory m = new CoachMemory(6);
        for (int i = 0; i < 9; i++) {
            m.add("q" + i, "a" + i);
        }
        assertEquals(6, m.turns().size());
        assertEquals("q3", m.turns().get(0).question());
        assertEquals(12, m.asMessages().size());
    }

    @Test
    void modelFailureGivesLabelledOfflineSnapshot() {
        PulseForgeFacade f = Fixtures.fatiguedFacade(ScriptedLlm.failing());
        AgentResponse r = f.askCoach("how am I doing?");
        assertTrue(r.source().startsWith("Offline"));
        assertTrue(r.answer().startsWith("The AI coach is unavailable right now"));
        assertTrue(r.answer().contains("Readiness") && r.answer().contains("Energy"));
        assertTrue(f.getProfile().getCoachNotes().isEmpty(), "offline output is not saved as AI advice");
    }

    @Test
    void blankQuestionIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Fixtures.facade(ScriptedLlm.failing()).askCoach("   "));
        assertThrows(IllegalArgumentException.class, () -> Fixtures.facade(ScriptedLlm.failing()).askCoach(null));
    }

    @Test
    void interceptorSeesOnlyToolsThatActuallyRun() {
        ScriptedLlm llm = new ScriptedLlm(
                "{\"action\":\"tool\",\"tool\":\"get_energy_balance\",\"args\":{}}",
                "{\"action\":\"tool\",\"tool\":\"made_up\",\"args\":{\"x\":1}}",
                "{\"action\":\"final\",\"answer\":\"done\"}");
        PulseForgeFacade f = Fixtures.facade(llm);
        List<String> seen = new ArrayList<>();
        f.setToolInterceptor((tool, args, exec) -> {
            String result = exec.get();
            seen.add(tool.name() + args + "=>" + result.substring(0, 6));
            return result;
        });
        f.askCoach("am I eating enough?");
        assertEquals(1, seen.size(), "unknown tool never executed: " + seen);
        assertTrue(seen.get(0).startsWith("get_energy_balance{}=>Energy"));
        f.setToolInterceptor(null);   // restores direct execution
    }

    @Test
    void toolExceptionsBecomeErrorObservations() {
        ToolRegistry tools = new ToolRegistry().register(AgentTool.of("boom", "always fails", a -> {
            throw new IllegalStateException("disk on fire");
        }));
        ScriptedLlm llm = new ScriptedLlm("{\"action\":\"tool\",\"tool\":\"boom\",\"args\":{}}", "{\"action\":\"final\",\"answer\":\"sorry\"}");
        AgentBridge bridge = new AgentBridge(llm, tools, new HypertrophyStrategy());
        AgentResponse r = bridge.queryAgent("go");
        assertEquals("sorry", r.answer());
        assertTrue(lastMessage(llm.requests.get(1)).contains("ERROR running boom: disk on fire"));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "LLM HTTP 503: { \"error\": { \"code\": 503, \"message\": \"high demand\" } }|the model service is temporarily unavailable, HTTP 503",
            "LLM HTTP 429: {\"error\":\"quota\"}|the model's rate limit was reached, HTTP 429",
            "LLM HTTP 401: {\"error\":\"bad key\"}|the model API key was rejected, HTTP 401",
            "LLM HTTP 400: [{\"error\":1}]|the model service rejected the request, HTTP 400",
            "LLM request timed out after 45s|LLM request timed out after 45s",
            "Malformed LLM response: {broken|Malformed LLM response",
    })
    void offlineReasonNeverLeaksRawProviderBodies(String raw, String expected) {
        String shown = AgentBridge.userFacingReason(raw);
        assertEquals(expected, shown);
        assertFalse(shown.contains("{"), "no JSON body in the user-facing reason");
    }

    @Test
    void offlineReasonHandlesEmptyAndLongMessages() {
        assertEquals("the model returned an error", AgentBridge.userFacingReason(null));
        assertTrue(AgentBridge.userFacingReason("x".repeat(500)).length() <= 123);
    }

    @Test
    void readOnlyToolsDoNotChangeState() {
        int records = 21;
        // Every advertised tool is safe to call repeatedly with empty arguments.
        for (String name : List.of("get_profile", "get_readiness", "get_biometric_trend", "get_energy_balance",
                "get_current_workout", "get_recent_sessions", "get_fatigue_status")) {
            ScriptedLlm llm = new ScriptedLlm("{\"action\":\"tool\",\"tool\":\"" + name + "\",\"args\":{}}",
                    "{\"action\":\"final\",\"answer\":\"ok\"}");
            PulseForgeFacade g = Fixtures.fatiguedFacade(llm);
            g.askCoach("check " + name);
            assertFalse(lastMessage(llm.requests.get(1)).contains("ERROR"), name + " failed");
            assertEquals(records, g.getProfile().getRecords().size());
            assertTrue(g.getProfile().getMeals().isEmpty() && g.getProfile().getSessions().isEmpty());
        }
    }

    @Test
    void promptRequiresFatigueScreenBeforeTrainingAdvice() {
        ScriptedLlm llm = new ScriptedLlm("{\"action\":\"final\",\"answer\":\"ok\"}");
        Fixtures.fatiguedFacade(llm).askCoach("Should I train hard today?");
        assertTrue(llm.requests.get(0).systemPrompt().contains("call BOTH get_readiness and"), "D-04");
        assertTrue(llm.requests.get(0).systemPrompt().contains("get_fatigue_status in this turn"), "D-04");
    }

    @Test
    void promptStatesTheCoachIsReadOnly() {
        ScriptedLlm llm = new ScriptedLlm("{\"action\":\"final\",\"answer\":\"ok\"}");
        Fixtures.fatiguedFacade(llm).askCoach("Publish my readiness snapshot");
        assertTrue(llm.requests.get(0).systemPrompt().contains("You are read-only"), "D-05");
    }

    @Test
    void readinessAndFatigueScreenBothReachTheModelBeforeItAnswers() {
        ScriptedLlm llm = new ScriptedLlm(
                "{\"action\":\"tool\",\"tool\":\"get_readiness\",\"args\":{}}",
                "{\"action\":\"tool\",\"tool\":\"get_fatigue_status\",\"args\":{}}",
                "{\"action\":\"final\",\"answer\":\"Take a deload.\"}");
        AgentResponse r = Fixtures.fatiguedFacade(llm).askCoach("Should I train hard today?");
        assertEquals(List.of("get_readiness", "get_fatigue_status"), r.toolTrace());
        assertTrue(lastMessage(llm.requests.get(2)).startsWith("TOOL RESULT [get_fatigue_status]"));
        assertTrue(lastMessage(llm.requests.get(2)).toUpperCase().contains("CRITICAL"));
    }
}

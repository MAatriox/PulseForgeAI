package com.pulseforge.json;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Covers {@link Json}: the protocol and LLM-output parser used by the agent and the KUMA entry point. */
class JsonTest {

    @Test
    void roundTripsNestedValues() {
        Map<String, Object> m = Json.map("a", 1.5, "b", List.of("x", "y\n\"q\""), "c", null, "d", true);
        Map<String, Object> back = Json.parseObject(Json.pretty(m));
        assertEquals(1.5, Json.num(back, "a", 0));
        assertEquals("y\n\"q\"", Json.arr(back, "b").get(1));
        assertTrue(back.containsKey("c"));
        assertTrue(Json.bool(back, "d", false));
    }

    @Test
    void stringifyKeepsOneLineForTheJsonLineProtocol() {
        String line = Json.stringify(Json.map("output", "line1\nline2\r\n\ttab \u0001 \"quoted\" café 💪"));
        assertFalse(line.contains("\n") || line.contains("\r"), "protocol output must be a single line: " + line);
        assertEquals("line1\nline2\r\n\ttab \u0001 \"quoted\" café 💪", Json.str(Json.parseObject(line), "output", null));
    }

    @Test
    void lenientParsingExtractsFencedModelJson() {
        Map<String, Object> fenced = Json.parseObjectLenient("Sure!\n```json\n{\"reps\": \"8-12\", \"k\": {\"z\": [1,2]}}\n```");
        assertEquals(12.0, Json.num(fenced, "reps", 0));      // ranges resolve to the upper bound
        assertEquals(2, Json.arr(Json.obj(fenced, "k"), "z").size());
    }

    @Test
    void wholeNumbersStringifyWithoutDecimals() {
        assertEquals("{\"n\":3,\"x\":2.5}", Json.stringify(Json.map("n", 3.0, "x", 2.5)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"a\": }", "{\"a\": 1", "[1, 2", "{\"a\": \"\\x\"}", "", "not json"})
    void malformedInputThrowsJsonException(String text) {
        assertThrows(JsonException.class, () -> Json.parse(text));
    }

    @Test
    void parseObjectRejectsNonObjects() {
        assertThrows(JsonException.class, () -> Json.parseObject("[1,2,3]"));
    }

    @Test
    void missingKeysFallBackToDefaults() {
        Map<String, Object> m = Json.parseObject("{\"a\":1}");
        assertEquals("def", Json.str(m, "missing", "def"));
        assertEquals(7, Json.num(m, "missing", 7));
    }
}

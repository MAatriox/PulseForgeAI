package com.pulseforge.llm;

import com.pulseforge.config.AppConfig;
import com.pulseforge.json.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Request building / response parsing of the provider clients, plus {@link AppConfig} and {@link LlmClientFactory}. */
class LlmClientsTest {

    @TempDir
    Path tmp;

    @Test
    void openAiBodyHasSystemMessagesImagesAndJsonMode() {
        OpenAiCompatibleLlmClient c = new OpenAiCompatibleLlmClient("k", "gpt-x", "https://api.example/v1/", 30);
        Map<String, Object> body = c.buildBody(LlmRequest.builder().system("sys").user("hi").assistant("yo")
                .userWithImage("look", new byte[]{1, 2}, "image/png").json(true).temperature(0.2).build());
        List<Map<String, Object>> msgs = Json.objArr(body, "messages");
        assertEquals(4, msgs.size());
        assertEquals("system", msgs.get(0).get("role"));
        assertEquals("assistant", msgs.get(2).get("role"));
        assertTrue(Json.stringify(msgs.get(3)).contains("data:image/png;base64,AQI="));
        assertEquals("json_object", Json.str(Json.obj(body, "response_format"), "type", ""));
    }

    @Test
    void openAiResponseParsing() throws Exception {
        assertEquals("hi", OpenAiCompatibleLlmClient.extractText("{\"choices\":[{\"message\":{\"content\":\"hi\"}}]}"));
        assertThrows(ModelInferenceException.class, () -> OpenAiCompatibleLlmClient.extractText("{\"choices\":[]}"));
        assertThrows(ModelInferenceException.class,
                () -> OpenAiCompatibleLlmClient.extractText("{\"choices\":[{\"message\":{\"content\":\"  \"}}]}"));
        assertThrows(ModelInferenceException.class, () -> OpenAiCompatibleLlmClient.extractText("<html>"));
    }

    @Test
    void geminiBodyAndResponseParsing() throws Exception {
        GeminiLlmClient g = new GeminiLlmClient("k", "gemini-x", "https://g/v1beta", 30);
        Map<String, Object> body = g.buildBody(LlmRequest.builder().system("sys").user("hi").assistant("yo").json(true).build());
        assertEquals("model", Json.objArr(body, "contents").get(1).get("role"));
        assertEquals("application/json", Json.str(Json.obj(body, "generationConfig"), "responseMimeType", ""));
        assertTrue(body.containsKey("systemInstruction"));
        assertEquals("ab", GeminiLlmClient.extractText(
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"a\"},{\"text\":\"b\"}]}}]}"));
        ModelInferenceException blocked = assertThrows(ModelInferenceException.class,
                () -> GeminiLlmClient.extractText("{\"candidates\":[],\"promptFeedback\":{\"blockReason\":\"SAFETY\"}}"));
        assertTrue(blocked.getMessage().contains("SAFETY"));
    }

    @Test
    void unconfiguredClientsFailFastWithoutNetwork() {
        assertFalse(new GeminiLlmClient("", "m", "https://g", 5).isConfigured());
        assertThrows(ModelInferenceException.class,
                () -> new GeminiLlmClient("", "m", "https://g", 5).generate(LlmRequest.builder().user("x").build()));
        assertTrue(new OpenAiCompatibleLlmClient("", "m", "http://localhost:11434/v1", 5).isConfigured(), "local Ollama needs no key");
    }

    @Test
    void configReadsDotEnvAndTreatsPlaceholderAsMissing() throws Exception {
        Path env = Files.writeString(tmp.resolve(".env"), """
                # comment
                LLM_PROVIDER=groq
                LLM_API_KEY=YOUR_LOCAL_API_KEY_HERE
                LLM_MODEL="llama-x"
                LLM_TIMEOUT_SECONDS=abc
                """);
        AppConfig cfg = AppConfig.load(env);
        // Real environment variables take precedence; only assert keys a CI/dev shell is unlikely to set.
        if (System.getenv("LLM_PROVIDER") == null) {
            assertEquals("groq", cfg.llmProvider());
            assertInstanceOf(OpenAiCompatibleLlmClient.class, LlmClientFactory.fromConfig(cfg));
        }
        if (System.getenv("LLM_API_KEY") == null) {
            assertEquals("", cfg.llmApiKey(), "placeholder is not a key");
        }
        if (System.getenv("LLM_TIMEOUT_SECONDS") == null) {
            assertEquals(45, cfg.llmTimeoutSeconds(), "bad number falls back to default");
        }
    }

    @Test
    void factoryDefaultsToGemini() {
        AppConfig cfg = AppConfig.of(Map.of("LLM_PROVIDER", "gemini"));
        if (System.getenv("LLM_PROVIDER") == null) {
            assertInstanceOf(GeminiLlmClient.class, LlmClientFactory.fromConfig(cfg));
        }
    }
}

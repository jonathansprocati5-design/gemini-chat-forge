package com.jonathan.geminichat.gemini;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class GeminiClientTest {

    @Test
    void executesFunctionCallingLoopAndPreservesThoughtSignature() throws IOException {
        List<String> receivedBodies = new ArrayList<>();
        List<String> receivedApiKeys = new ArrayList<>();
        AtomicInteger callCount = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models/gemini-3.5-flash-lite:generateContent", exchange -> {
            receivedApiKeys.add(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            receivedBodies.add(reqBody);

            int call = callCount.incrementAndGet();
            String respJson;
            if (call == 1) {
                respJson = """
                        {
                          "candidates": [{
                            "content": {
                              "role": "model",
                              "parts": [
                                {"text": "internal thought", "thought": true},
                                {
                                  "functionCall": {"name": "get_server_status", "args": {}},
                                  "thoughtSignature": "sig-abc-123"
                                }
                              ]
                            }
                          }]
                        }
                        """;
            } else {
                respJson = """
                        {
                          "candidates": [{
                            "content": {
                              "role": "model",
                              "parts": [
                                {"text": "thinking...", "thought": true},
                                {"text": "O servidor esta com 20.0 TPS!"}
                              ]
                            }
                          }]
                        }
                        """;
            }

            byte[] bytes = respJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            GeminiClient client = new GeminiClient();
            GeminiClient.RequestConfig cfg = new GeminiClient.RequestConfig(
                    "test-api-key",
                    "gemini-3.5-flash-lite",
                    "http://127.0.0.1:" + port + "/v1beta",
                    "Sistema teste",
                    10,
                    256,
                    3
            );

            JsonArray dummyTools = new JsonArray();
            GeminiClient.Response response = client.generateReply(
                    cfg,
                    List.of(),
                    "Como esta o TPS?",
                    dummyTools,
                    (name, args) -> {
                        assertEquals("get_server_status", name);
                        JsonObject out = new JsonObject();
                        out.addProperty("estimatedTps", 20.0);
                        return out;
                    }
            );

            assertTrue(response.success());
            assertEquals("O servidor esta com 20.0 TPS!", response.text());
            assertEquals(1, response.toolCallsExecuted());
            assertEquals(2, receivedBodies.size());
            assertEquals("test-api-key", receivedApiKeys.get(0));

            // Verify second request preserved thoughtSignature verbatim and sent functionResponse
            JsonObject secondPayload = JsonParser.parseString(receivedBodies.get(1)).getAsJsonObject();
            JsonArray contents = secondPayload.getAsJsonArray("contents");
            assertEquals(3, contents.size());
            assertTrue(contents.get(1).toString().contains("sig-abc-123"));
            assertTrue(contents.get(2).toString().contains("functionResponse"));
            assertTrue(contents.get(2).toString().contains("20.0"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void handlesHttp401Gracefully() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models/gemini-3.5-flash-lite:generateContent", exchange -> {
            byte[] bytes = "{\"error\":{\"message\":\"API key not valid\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(401, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            GeminiClient client = new GeminiClient();
            GeminiClient.RequestConfig cfg = new GeminiClient.RequestConfig(
                    "bad-key",
                    "gemini-3.5-flash-lite",
                    "http://127.0.0.1:" + port + "/v1beta",
                    "",
                    10,
                    256,
                    3
            );

            GeminiClient.Response response = client.generateReply(cfg, List.of(), "oi", null, null);
            assertFalse(response.success());
            assertNotNull(response.errorMessage());
            assertTrue(response.errorMessage().contains("API Key"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void supportsMultimodalAttachmentsAndMultimodalFunctionResponses() throws IOException {
        List<String> receivedBodies = new ArrayList<>();
        AtomicInteger callCount = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models/gemini-3.5-flash-lite:generateContent", exchange -> {
            receivedBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int call = callCount.incrementAndGet();
            String respJson = call == 1
                    ? """
                      {
                        "candidates": [{
                          "content": {
                            "role": "model",
                            "parts": [{
                              "functionCall": {"id": "call-42", "name": "capture_player_screen", "args": {"reason": "ver menu"}}
                            }]
                          }
                        }]
                      }
                      """
                    : """
                      {
                        "candidates": [{
                          "content": {
                            "role": "model",
                            "parts": [{"text": "Estou vendo a bancada de armas do TACZ na sua tela!"}]
                          }
                        }]
                      }
                      """;

            byte[] bytes = respJson.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            GeminiClient client = new GeminiClient();
            GeminiClient.RequestConfig cfg = new GeminiClient.RequestConfig(
                    "test-key",
                    "gemini-3.5-flash-lite",
                    "http://127.0.0.1:" + port + "/v1beta",
                    "",
                    10,
                    256,
                    3
            );

            List<GeminiClient.MediaAttachment> userImg = List.of(
                    new GeminiClient.MediaAttachment("image/png", "AQID", "discord_print.png")
            );
            GeminiClient.Response res = client.generateReplyMultimodal(
                    cfg,
                    List.of(),
                    "Olha minha tela",
                    userImg,
                    new JsonArray(),
                    (name, args) -> {
                        assertEquals("capture_player_screen", name);
                        JsonObject json = new JsonObject();
                        json.addProperty("captured", true);
                        JsonObject ref = new JsonObject();
                        ref.addProperty("$ref", "minecraft_screen.jpg");
                        json.add("screenshot", ref);
                        return GeminiClient.ToolResult.withMedia(
                                json,
                                new GeminiClient.MediaAttachment("image/jpeg", "BAUG", "minecraft_screen.jpg")
                        );
                    }
            );

            assertTrue(res.success());
            assertTrue(res.text().contains("TACZ"));
            assertEquals(2, receivedBodies.size());

            // First payload includes user image attachment
            assertTrue(receivedBodies.get(0).contains("\"mimeType\":\"image/png\""));
            assertTrue(receivedBodies.get(0).contains("\"data\":\"AQID\""));

            // Second payload echoes functionCall id and embeds screenshot in functionResponse.parts
            assertTrue(receivedBodies.get(1).contains("\"id\":\"call-42\""));
            assertTrue(receivedBodies.get(1).contains("\"displayName\":\"minecraft_screen.jpg\""));
            assertTrue(receivedBodies.get(1).contains("\"data\":\"BAUG\""));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void resolvesThinkingLevelPerModelAndSerializesInPayload() {
        assertEquals("MINIMAL", GeminiClient.resolveThinkingLevel("gemini-3.5-flash-lite", "FAST"));
        assertEquals("MINIMAL", GeminiClient.resolveThinkingLevel("gemini-3.6-flash", "FAST"));
        assertEquals("LOW", GeminiClient.resolveThinkingLevel("gemini-3.8-flash", "FAST"));
        assertEquals("LOW", GeminiClient.resolveThinkingLevel("gemini-3.8-flash", "MINIMAL"));
        assertEquals("MEDIUM", GeminiClient.resolveThinkingLevel("gemini-3.8-flash", "medium"));
        assertNull(GeminiClient.resolveThinkingLevel("gemini-2.5-flash", "FAST"));
        assertNull(GeminiClient.resolveThinkingLevel("gemini-3.5-flash-lite", "DEFAULT"));

        GeminiClient.RequestConfig fastCfg = new GeminiClient.RequestConfig(
                "key", "gemini-3.5-flash-lite", "http://localhost", "sys", 10, 384, 3, "FAST"
        );
        JsonObject payload = GeminiClient.buildPayload(fastCfg, new JsonArray(), null);
        assertFalse(payload.has("tools"));
        assertEquals("MINIMAL", payload.getAsJsonObject("generationConfig")
                .getAsJsonObject("thinkingConfig")
                .get("thinkingLevel").getAsString());

        GeminiClient.RequestConfig defaultCfg = new GeminiClient.RequestConfig(
                "key", "gemini-3.5-flash-lite", "http://localhost", "sys", 10, 384, 3, "DEFAULT"
        );
        JsonObject defaultPayload = GeminiClient.buildPayload(defaultCfg, new JsonArray(), null);
        assertFalse(defaultPayload.getAsJsonObject("generationConfig").has("thinkingConfig"));
    }
}


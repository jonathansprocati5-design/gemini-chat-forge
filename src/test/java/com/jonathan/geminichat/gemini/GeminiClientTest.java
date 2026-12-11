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
}

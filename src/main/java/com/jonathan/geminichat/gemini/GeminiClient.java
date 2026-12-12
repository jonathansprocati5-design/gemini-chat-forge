package com.jonathan.geminichat.gemini;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jonathan.geminichat.memory.ConversationMemory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

/**
 * Lightweight Gemini REST API client using Java 17's built-in {@link HttpClient} and Gson.
 * Supports:
 * <ul>
 *     <li>Multi-turn conversation history</li>
 *     <li>Multimodal user attachments (e.g. screenshots sent on Discord)</li>
 *     <li>Function Calling with verbatim model content preservation (including {@code thoughtSignature}
 *     and {@code id} matching for Gemini 3.x+ models)</li>
 *     <li>Multimodal Function Responses ({@code functionResponse.parts[].inlineData} for live Minecraft screen capture)</li>
 * </ul>
 */
public final class GeminiClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(GeminiClient.class);

    public record MediaAttachment(String mimeType, String base64Data, String displayName) {
    }

    public record ToolResult(JsonObject responseJson, List<MediaAttachment> mediaAttachments) {
        public static ToolResult json(JsonObject responseJson) {
            return new ToolResult(responseJson, List.of());
        }

        public static ToolResult withMedia(JsonObject responseJson, MediaAttachment... attachments) {
            return new ToolResult(responseJson, attachments != null ? List.of(attachments) : List.of());
        }
    }

    public record RequestConfig(
            String apiKey,
            String model,
            String apiBaseUrl,
            String systemPrompt,
            int timeoutSeconds,
            int maxOutputTokens,
            int maxToolRounds,
            String thinkingLevel
    ) {
        public RequestConfig(
                String apiKey,
                String model,
                String apiBaseUrl,
                String systemPrompt,
                int timeoutSeconds,
                int maxOutputTokens,
                int maxToolRounds
        ) {
            this(apiKey, model, apiBaseUrl, systemPrompt, timeoutSeconds, maxOutputTokens, maxToolRounds, "FAST");
        }
    }

    public record Response(boolean success, String text, String errorMessage, int toolCallsExecuted) {
        public static Response ok(String text, int toolCalls) {
            return new Response(true, text, null, toolCalls);
        }

        public static Response fail(String errorMessage) {
            return new Response(false, null, errorMessage, 0);
        }
    }

    private final HttpClient httpClient;

    public GeminiClient() {
        this(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build());
    }

    public GeminiClient(HttpClient httpClient) {
        this.httpClient = httpClient;
    }

    /**
     * Convenience overload for text-only requests with JSON-only tools.
     */
    public Response generateReply(
            RequestConfig config,
            List<ConversationMemory.ChatMessage> history,
            String currentUserMessage,
            JsonArray toolsSchema,
            BiFunction<String, JsonObject, JsonObject> jsonToolExecutor
    ) {
        BiFunction<String, JsonObject, ToolResult> wrapped = jsonToolExecutor != null
                ? (name, args) -> ToolResult.json(jsonToolExecutor.apply(name, args))
                : null;
        return generateReplyMultimodal(config, history, currentUserMessage, List.of(), toolsSchema, wrapped);
    }

    /**
     * Sends a prompt (optionally with images/media attachments) to Gemini with history and multimodal tools.
     */
    public Response generateReplyMultimodal(
            RequestConfig config,
            List<ConversationMemory.ChatMessage> history,
            String currentUserMessage,
            List<MediaAttachment> userAttachments,
            JsonArray toolsSchema,
            BiFunction<String, JsonObject, ToolResult> toolExecutor
    ) {
        if (config.apiKey() == null || config.apiKey().isBlank()) {
            return Response.fail("API Key do Gemini nao configurada. Edite config/geminichat.toml ou defina GEMINI_API_KEY.");
        }

        JsonArray contents = buildInitialContents(history, currentUserMessage, userAttachments);
        int maxRounds = Math.max(1, config.maxToolRounds());
        int totalToolCalls = 0;

        for (int round = 0; round <= maxRounds; round++) {
            JsonObject payload = buildPayload(config, contents, toolsSchema);
            HttpResult httpResult = postGenerateContent(config, payload);
            if (!httpResult.success()) {
                return Response.fail(httpResult.errorMessage());
            }

            JsonObject body;
            try {
                body = JsonParser.parseString(httpResult.body()).getAsJsonObject();
            } catch (Exception e) {
                LOGGER.error("Resposta JSON invalida da API Gemini: {}", httpResult.body(), e);
                return Response.fail("Resposta invalida recebida da API do Gemini.");
            }

            JsonArray candidates = body.getAsJsonArray("candidates");
            if (candidates == null || candidates.isEmpty()) {
                String blockReason = extractBlockReason(body);
                return Response.fail(blockReason != null
                        ? "O Gemini nao retornou resposta (" + blockReason + ")."
                        : "O Gemini nao retornou nenhuma resposta.");
            }

            JsonObject firstCandidate = candidates.get(0).getAsJsonObject();
            JsonObject modelContent = firstCandidate.getAsJsonObject("content");
            if (modelContent == null || !modelContent.has("parts")) {
                String finishReason = firstCandidate.has("finishReason")
                        ? firstCandidate.get("finishReason").getAsString()
                        : "desconhecido";
                return Response.fail("Resposta vazia do Gemini (motivo: " + finishReason + ").");
            }

            JsonArray parts = modelContent.getAsJsonArray("parts");
            List<JsonObject> functionCalls = new ArrayList<>();
            StringBuilder textReply = new StringBuilder();

            for (JsonElement partEl : parts) {
                if (!partEl.isJsonObject()) continue;
                JsonObject part = partEl.getAsJsonObject();

                if (part.has("functionCall") && part.get("functionCall").isJsonObject()) {
                    functionCalls.add(part.getAsJsonObject("functionCall"));
                } else if (part.has("text") && !part.get("text").isJsonNull()) {
                    boolean isThought = part.has("thought")
                            && !part.get("thought").isJsonNull()
                            && part.get("thought").getAsBoolean();
                    if (!isThought) {
                        if (!textReply.isEmpty()) {
                            textReply.append("\n");
                        }
                        textReply.append(part.get("text").getAsString());
                    }
                }
            }

            if (!functionCalls.isEmpty() && toolExecutor != null && round < maxRounds) {
                // Preserve model content verbatim (including thoughtSignature fields) for Gemini 3.x+
                contents.add(modelContent.deepCopy());

                JsonObject userFunctionResponseTurn = new JsonObject();
                userFunctionResponseTurn.addProperty("role", "user");
                JsonArray responseParts = new JsonArray();

                for (JsonObject fnCall : functionCalls) {
                    String fnName = fnCall.has("name") ? fnCall.get("name").getAsString() : "";
                    String fnId = fnCall.has("id") && !fnCall.get("id").isJsonNull()
                            ? fnCall.get("id").getAsString()
                            : null;
                    JsonObject fnArgs = fnCall.has("args") && fnCall.get("args").isJsonObject()
                            ? fnCall.getAsJsonObject("args")
                            : new JsonObject();

                    LOGGER.debug("Executando tool call do Gemini: {}({})", fnName, fnArgs);
                    ToolResult toolResult = toolExecutor.apply(fnName, fnArgs);
                    JsonObject fnResultJson = (toolResult != null && toolResult.responseJson() != null)
                            ? toolResult.responseJson()
                            : defaultOkJson();
                    List<MediaAttachment> mediaAttachments = (toolResult != null && toolResult.mediaAttachments() != null)
                            ? toolResult.mediaAttachments()
                            : List.of();
                    totalToolCalls++;

                    JsonObject fnResponse = new JsonObject();
                    if (fnId != null && !fnId.isBlank()) {
                        fnResponse.addProperty("id", fnId);
                    }
                    fnResponse.addProperty("name", fnName);
                    fnResponse.add("response", fnResultJson);

                    // Attach multimodal blobs inside functionResponse.parts per Gemini 3.x API spec
                    if (!mediaAttachments.isEmpty()) {
                        JsonArray mediaParts = new JsonArray();
                        for (MediaAttachment media : mediaAttachments) {
                            if (media == null || media.base64Data() == null || media.base64Data().isBlank()) {
                                continue;
                            }
                            JsonObject inlineData = new JsonObject();
                            inlineData.addProperty("mimeType", media.mimeType());
                            inlineData.addProperty("data", media.base64Data());
                            if (media.displayName() != null && !media.displayName().isBlank()) {
                                inlineData.addProperty("displayName", media.displayName());
                            }
                            JsonObject mediaPart = new JsonObject();
                            mediaPart.add("inlineData", inlineData);
                            mediaParts.add(mediaPart);
                        }
                        if (!mediaParts.isEmpty()) {
                            fnResponse.add("parts", mediaParts);
                        }
                    }

                    JsonObject partWrapper = new JsonObject();
                    partWrapper.add("functionResponse", fnResponse);
                    responseParts.add(partWrapper);
                }

                userFunctionResponseTurn.add("parts", responseParts);
                contents.add(userFunctionResponseTurn);
                continue;
            }

            String finalText = textReply.toString().trim();
            if (finalText.isEmpty()) {
                return Response.fail("O Gemini concluiu sem gerar texto de resposta.");
            }
            return Response.ok(finalText, totalToolCalls);
        }

        return Response.fail("Limite de chamadas de ferramenta atingido antes de gerar uma resposta final.");
    }

    static JsonArray buildInitialContents(
            List<ConversationMemory.ChatMessage> history,
            String currentUserMessage,
            List<MediaAttachment> userAttachments
    ) {
        JsonArray contents = new JsonArray();
        if (history != null) {
            for (ConversationMemory.ChatMessage msg : history) {
                contents.add(createTextTurn(msg.role(), msg.text()));
            }
        }
        contents.add(createUserTurn(currentUserMessage, userAttachments));
        return contents;
    }

    static JsonObject buildPayload(RequestConfig config, JsonArray contents, JsonArray toolsSchema) {
        JsonObject payload = new JsonObject();

        if (config.systemPrompt() != null && !config.systemPrompt().isBlank()) {
            JsonObject sysInstruction = new JsonObject();
            JsonArray sysParts = new JsonArray();
            JsonObject textPart = new JsonObject();
            textPart.addProperty("text", config.systemPrompt());
            sysParts.add(textPart);
            sysInstruction.add("parts", sysParts);
            payload.add("systemInstruction", sysInstruction);
        }

        payload.add("contents", contents);

        if (toolsSchema != null && !toolsSchema.isEmpty()) {
            payload.add("tools", toolsSchema);
        }

        JsonObject genConfig = new JsonObject();
        genConfig.addProperty("maxOutputTokens", config.maxOutputTokens());
        String resolvedThinking = resolveThinkingLevel(config.model(), config.thinkingLevel());
        if (resolvedThinking != null) {
            JsonObject thinkingConfig = new JsonObject();
            thinkingConfig.addProperty("thinkingLevel", resolvedThinking);
            genConfig.add("thinkingConfig", thinkingConfig);
        }
        payload.add("generationConfig", genConfig);

        return payload;
    }

    /**
     * Resolves configured thinking level to an API-valid uppercase ThinkingLevel enum
     * (or {@code null} to use the model's server default).
     * {@code FAST} maps to {@code MINIMAL} on Gemini 3.5/3.1/3.6 Flash models and {@code LOW}
     * on models like {@code gemini-3.8-flash} / Gemini 4 that don't support {@code MINIMAL}.
     */
    static String resolveThinkingLevel(String model, String configuredLevel) {
        if (configuredLevel == null || configuredLevel.isBlank()) {
            return null;
        }
        String level = configuredLevel.trim().toUpperCase(java.util.Locale.ROOT);
        if ("DEFAULT".equals(level) || "AUTO".equals(level)) {
            return null;
        }
        String m = model != null ? model.trim().toLowerCase(java.util.Locale.ROOT) : "";
        boolean supportsThinkingLevel = m.startsWith("gemini-3") || m.startsWith("gemini-4");
        if (!supportsThinkingLevel) {
            return null;
        }
        boolean supportsMinimal = m.contains("flash-lite") || m.startsWith("gemini-3.6-flash") || m.startsWith("gemini-3-flash");

        if ("FAST".equals(level)) {
            return supportsMinimal ? "MINIMAL" : "LOW";
        }
        if ("MINIMAL".equals(level) && !supportsMinimal) {
            return "LOW";
        }
        if ("MINIMAL".equals(level) || "LOW".equals(level) || "MEDIUM".equals(level) || "HIGH".equals(level)) {
            return level;
        }
        return null;
    }

    private static JsonObject createTextTurn(String role, String text) {
        JsonObject turn = new JsonObject();
        turn.addProperty("role", role);
        JsonArray parts = new JsonArray();
        JsonObject part = new JsonObject();
        part.addProperty("text", text);
        parts.add(part);
        turn.add("parts", parts);
        return turn;
    }

    private static JsonObject createUserTurn(String text, List<MediaAttachment> attachments) {
        JsonObject turn = new JsonObject();
        turn.addProperty("role", "user");
        JsonArray parts = new JsonArray();

        if (text != null && !text.isBlank()) {
            JsonObject textPart = new JsonObject();
            textPart.addProperty("text", text);
            parts.add(textPart);
        }

        if (attachments != null) {
            for (MediaAttachment media : attachments) {
                if (media == null || media.base64Data() == null || media.base64Data().isBlank()) {
                    continue;
                }
                JsonObject inlineData = new JsonObject();
                inlineData.addProperty("mimeType", media.mimeType());
                inlineData.addProperty("data", media.base64Data());
                JsonObject mediaPart = new JsonObject();
                mediaPart.add("inlineData", inlineData);
                parts.add(mediaPart);
            }
        }

        turn.add("parts", parts);
        return turn;
    }

    private static JsonObject defaultOkJson() {
        JsonObject obj = new JsonObject();
        obj.addProperty("status", "ok");
        return obj;
    }

    private record HttpResult(boolean success, String body, String errorMessage) {
    }

    private HttpResult postGenerateContent(RequestConfig config, JsonObject payload) {
        String baseUrl = config.apiBaseUrl().endsWith("/")
                ? config.apiBaseUrl().substring(0, config.apiBaseUrl().length() - 1)
                : config.apiBaseUrl();
        String encodedModel = URLEncoder.encode(config.model().trim(), StandardCharsets.UTF_8);
        String endpoint = baseUrl + "/models/" + encodedModel + ":generateContent";

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(Math.max(5, config.timeoutSeconds())))
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", config.apiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();

            if (status >= 200 && status < 300) {
                return new HttpResult(true, response.body(), null);
            }

            String apiError = extractApiErrorMessage(response.body());
            LOGGER.warn("Gemini API retornou HTTP {}: {}", status, response.body());

            return switch (status) {
                case 400 -> new HttpResult(false, null, "Requisicao invalida na API Gemini" + formatSuffix(apiError));
                case 401, 403 -> new HttpResult(false, null, "API Key do Gemini invalida ou sem permissao. Verifique config/geminichat.toml.");
                case 404 -> new HttpResult(false, null, "Modelo '" + config.model() + "' nao encontrado na API Gemini. Verifique config/geminichat.toml.");
                case 429 -> new HttpResult(false, null, "Limite de requisicoes da API Gemini atingido. Tente novamente em alguns segundos.");
                default -> new HttpResult(false, null, "Erro HTTP " + status + " na API Gemini" + formatSuffix(apiError));
            };
        } catch (java.net.http.HttpTimeoutException e) {
            LOGGER.warn("Timeout ao chamar API do Gemini ({}s)", config.timeoutSeconds());
            return new HttpResult(false, null, "O Gemini demorou muito para responder (timeout). Tente novamente.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new HttpResult(false, null, "Requisicao ao Gemini foi interrompida.");
        } catch (Exception e) {
            LOGGER.error("Erro de rede ao conectar na API do Gemini", e);
            return new HttpResult(false, null, "Nao foi possivel conectar a API do Gemini: " + e.getMessage());
        }
    }

    private static String extractApiErrorMessage(String body) {
        if (body == null || body.isBlank()) return null;
        try {
            JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
            if (obj.has("error") && obj.get("error").isJsonObject()) {
                JsonObject err = obj.getAsJsonObject("error");
                if (err.has("message")) {
                    return err.get("message").getAsString();
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String extractBlockReason(JsonObject body) {
        if (body.has("promptFeedback") && body.get("promptFeedback").isJsonObject()) {
            JsonObject feedback = body.getAsJsonObject("promptFeedback");
            if (feedback.has("blockReason")) {
                return feedback.get("blockReason").getAsString();
            }
        }
        return null;
    }

    private static String formatSuffix(String detail) {
        if (detail == null || detail.isBlank()) return ".";
        String trimmed = detail.length() > 140 ? detail.substring(0, 140) + "..." : detail;
        return ": " + trimmed;
    }
}

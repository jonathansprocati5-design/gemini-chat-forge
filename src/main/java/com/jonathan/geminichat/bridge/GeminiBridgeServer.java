package com.jonathan.geminichat.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jonathan.geminichat.chat.GeminiService;
import com.jonathan.geminichat.chat.TriggerParser;
import com.jonathan.geminichat.config.GeminiConfig;
import com.jonathan.geminichat.gemini.GeminiClient;
import com.jonathan.geminichat.memory.ConversationMemory;
import com.jonathan.geminichat.tools.ServerToolExecutor;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Embedded local HTTP bridge allowing the companion Discord voice & image bot to share
 * the exact same conversation memory, live Minecraft game context, vision tools, and OP controls.
 * Uses JDK 17's built-in {@link HttpServer} with Bearer token authentication.
 */
public final class GeminiBridgeServer {
    private static final Logger LOGGER = LoggerFactory.getLogger(GeminiBridgeServer.class);
    private static final int MAX_REQUEST_BYTES = 12 * 1024 * 1024; // 12 MB (up to a few Discord images)
    private static final int MAX_ATTACHMENTS = 4;

    private final GeminiService geminiService;
    private final DiscordActionBridge actionBridge;
    private volatile MinecraftServer minecraftServer;
    private HttpServer httpServer;
    private ExecutorService httpExecutor;
    private String boundHost;
    private int boundPort;

    public GeminiBridgeServer(GeminiService geminiService, DiscordActionBridge actionBridge) {
        this.geminiService = geminiService;
        this.actionBridge = actionBridge;
    }

    public boolean isDiscordBotConnected() {
        return actionBridge != null && actionBridge.isBotConnected();
    }

    public synchronized boolean startOrRestart(MinecraftServer server) {
        this.minecraftServer = server;
        stop();

        if (!GeminiConfig.ENABLE_BRIDGE.get()) {
            LOGGER.info("Ponte HTTP do Discord desativada em config/{} (enableBridge = false).", GeminiConfig.CONFIG_FILE_NAME);
            return false;
        }

        String token = GeminiConfig.BRIDGE_TOKEN.get();
        if (token == null || token.isBlank()) {
            LOGGER.warn("Ponte HTTP do Discord ativada, mas 'bridgeToken' esta vazio! Use '/gemini bridge gentoken' ou defina em config/{}.",
                    GeminiConfig.CONFIG_FILE_NAME);
            return false;
        }

        String host = GeminiConfig.BRIDGE_HOST.get();
        int port = GeminiConfig.BRIDGE_PORT.get();
        if (host == null || host.isBlank()) {
            host = "127.0.0.1";
        }

        try {
            HttpServer srv = HttpServer.create(new InetSocketAddress(host, port), 0);
            srv.createContext("/api/v1/health", this::handleHealth);
            srv.createContext("/api/v1/chat", this::handleChat);
            srv.createContext("/api/v1/link", this::handleLink);
            srv.createContext("/api/v1/unlink", this::handleUnlink);
            srv.createContext("/api/v1/memory/clear", this::handleClearMemory);
            srv.createContext("/api/v1/actions/poll", this::handleActionsPoll);
            srv.createContext("/api/v1/actions/result", this::handleActionResult);

            AtomicInteger id = new AtomicInteger(1);
            ExecutorService exec = Executors.newFixedThreadPool(8, r -> {
                Thread t = new Thread(r, "GeminiBridge-HTTP-" + id.getAndIncrement());
                t.setDaemon(true);
                return t;
            });
            srv.setExecutor(exec);
            srv.start();

            this.httpServer = srv;
            this.httpExecutor = exec;
            this.boundHost = host;
            this.boundPort = srv.getAddress().getPort();

            LOGGER.info("Ponte HTTP do Discord iniciada em http://{}:{}", boundHost, boundPort);
            return true;
        } catch (IOException e) {
            LOGGER.error("Falha ao iniciar ponte HTTP do Discord em {}:{}", host, port, e);
            return false;
        }
    }

    public synchronized void stop() {
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
            LOGGER.info("Ponte HTTP do Discord parada.");
        }
        if (httpExecutor != null) {
            httpExecutor.shutdownNow();
            httpExecutor = null;
        }
    }

    public synchronized boolean isRunning() {
        return httpServer != null;
    }

    public synchronized String getBoundAddress() {
        return isRunning() ? "http://" + boundHost + ":" + boundPort : "inativa";
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, errorObj("Metodo nao permitido."));
            return;
        }
        if (!authorize(exchange)) {
            sendJson(exchange, 401, errorObj("Token de autorizacao invalido."));
            return;
        }

        MinecraftServer srv = this.minecraftServer;
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("version", "2.4.0");
        out.addProperty("model", GeminiConfig.MODEL.get());
        out.addProperty("apiKeyConfigured", GeminiConfig.isApiKeyConfigured());
        out.addProperty("onlinePlayers", srv != null ? srv.getPlayerCount() : 0);
        out.addProperty("maxPlayers", srv != null ? srv.getMaxPlayers() : 0);
        out.addProperty("linkedAccounts", geminiService.getAccountLinkStore().count());
        out.addProperty("publicMemorySize", geminiService.getMemory().size(ConversationMemory.PUBLIC_KEY));
        out.addProperty("raycastVisionEnabled", GeminiConfig.ENABLE_RAYCAST_VISION.get());
        out.addProperty("screenCaptureEnabled", GeminiConfig.ENABLE_SCREEN_CAPTURE.get());
        out.addProperty("discordBotConnected", isDiscordBotConnected());
        sendJson(exchange, 200, out);
    }

    private void handleChat(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, errorObj("Metodo nao permitido."));
            return;
        }
        if (!authorize(exchange)) {
            sendJson(exchange, 401, errorObj("Token de autorizacao invalido."));
            return;
        }

        JsonObject body = parseJsonBody(exchange);
        if (body == null) {
            sendJson(exchange, 400, errorObj("Corpo JSON invalido ou grande demais."));
            return;
        }

        String prompt = getString(body, "prompt", "");
        String discordUserId = getString(body, "discordUserId", "");
        String discordUsername = getString(body, "discordUsername", "DiscordUser");
        String source = getString(body, "source", "discord_chat");
        String visRaw = getString(body, "visibility", "PUBLIC").toUpperCase(Locale.ROOT);
        TriggerParser.Visibility visibility = "PRIVATE".equals(visRaw)
                ? TriggerParser.Visibility.PRIVATE
                : TriggerParser.Visibility.PUBLIC;

        List<GeminiClient.MediaAttachment> attachments = new ArrayList<>();
        if (body.has("attachments") && body.get("attachments").isJsonArray()) {
            JsonArray arr = body.getAsJsonArray("attachments");
            for (int i = 0; i < Math.min(arr.size(), MAX_ATTACHMENTS); i++) {
                JsonElement el = arr.get(i);
                if (!el.isJsonObject()) continue;
                JsonObject att = el.getAsJsonObject();
                String mime = getString(att, "mimeType", "");
                String data = getString(att, "data", "");
                String name = getString(att, "displayName", "discord_image_" + (i + 1));
                if (!mime.isEmpty() && !data.isEmpty()) {
                    attachments.add(new GeminiClient.MediaAttachment(mime, data, name));
                }
            }
        }

        GeminiService.ExternalPromptRequest req = new GeminiService.ExternalPromptRequest(
                prompt,
                discordUserId,
                discordUsername,
                visibility,
                source,
                attachments
        );

        try {
            int waitSeconds = Math.max(15, GeminiConfig.REQUEST_TIMEOUT_SECONDS.get() + 20);
            GeminiService.ExternalPromptResult res = geminiService
                    .handleExternalPrompt(this.minecraftServer, req)
                    .get(waitSeconds, TimeUnit.SECONDS);

            JsonObject out = new JsonObject();
            out.addProperty("success", res.success());
            if (res.success()) {
                out.addProperty("reply", res.reply());
            } else {
                out.addProperty("error", res.errorMessage());
            }
            out.addProperty("visibility", res.visibility().name());
            out.addProperty("toolCallsExecuted", res.toolCallsExecuted());
            if (res.linkedMinecraftName() != null) {
                out.addProperty("linkedMinecraftName", res.linkedMinecraftName());
            }
            out.addProperty("playerOnline", res.playerOnline());
            sendJson(exchange, res.success() ? 200 : 502, out);
        } catch (Exception e) {
            LOGGER.warn("Erro ao processar /api/v1/chat da ponte Discord", e);
            sendJson(exchange, 504, errorObj("Tempo esgotado ou erro ao consultar Gemini: " + e.getMessage()));
        }
    }

    private void handleLink(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, errorObj("Metodo nao permitido."));
            return;
        }
        if (!authorize(exchange)) {
            sendJson(exchange, 401, errorObj("Token de autorizacao invalido."));
            return;
        }

        JsonObject body = parseJsonBody(exchange);
        if (body == null) {
            sendJson(exchange, 400, errorObj("JSON invalido."));
            return;
        }

        String code = getString(body, "code", "");
        String discordUserId = getString(body, "discordUserId", "");
        String discordUsername = getString(body, "discordUsername", discordUserId);

        Optional<AccountLinkStore.LinkedAccount> linked = geminiService.getAccountLinkStore()
                .consumeLinkCode(code, discordUserId, discordUsername);
        if (linked.isEmpty()) {
            sendJson(exchange, 400, errorObj("Codigo invalido ou expirado. Gere um novo codigo no Minecraft com '/gemini link'."));
            return;
        }

        AccountLinkStore.LinkedAccount acc = linked.get();
        JsonObject out = new JsonObject();
        out.addProperty("success", true);
        out.addProperty("minecraftName", acc.minecraftName());
        out.addProperty("minecraftUuid", acc.minecraftUuid().toString());
        sendJson(exchange, 200, out);
    }

    private void handleUnlink(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, errorObj("Metodo nao permitido."));
            return;
        }
        if (!authorize(exchange)) {
            sendJson(exchange, 401, errorObj("Token de autorizacao invalido."));
            return;
        }

        JsonObject body = parseJsonBody(exchange);
        if (body == null) {
            sendJson(exchange, 400, errorObj("JSON invalido."));
            return;
        }

        String discordUserId = getString(body, "discordUserId", "");
        boolean removed = geminiService.getAccountLinkStore().unlinkByDiscordId(discordUserId);
        JsonObject out = new JsonObject();
        out.addProperty("success", true);
        out.addProperty("unlinked", removed);
        sendJson(exchange, 200, out);
    }

    private void handleClearMemory(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, errorObj("Metodo nao permitido."));
            return;
        }
        if (!authorize(exchange)) {
            sendJson(exchange, 401, errorObj("Token de autorizacao invalido."));
            return;
        }

        JsonObject body = parseJsonBody(exchange);
        if (body == null) {
            sendJson(exchange, 400, errorObj("JSON invalido."));
            return;
        }

        String discordUserId = getString(body, "discordUserId", "");
        String scope = getString(body, "scope", "private").toLowerCase(Locale.ROOT);
        Optional<AccountLinkStore.LinkedAccount> linked = geminiService.getAccountLinkStore().findByDiscordId(discordUserId);

        if ("public".equals(scope)) {
            if (linked.isEmpty() || !checkOpForLinked(linked.get())) {
                sendJson(exchange, 403, errorObj("Apenas OPs do Minecraft vinculados podem limpar a memoria publica."));
                return;
            }
            int removed = geminiService.getMemory().clear(ConversationMemory.PUBLIC_KEY);
            JsonObject out = new JsonObject();
            out.addProperty("success", true);
            out.addProperty("scope", "public");
            out.addProperty("removedMessages", removed);
            sendJson(exchange, 200, out);
            return;
        }

        String privateKey = linked.isPresent()
                ? ConversationMemory.privateKey(linked.get().minecraftUuid())
                : ConversationMemory.privateDiscordKey(discordUserId);
        int removed = geminiService.getMemory().clear(privateKey);
        JsonObject out = new JsonObject();
        out.addProperty("success", true);
        out.addProperty("scope", "private");
        out.addProperty("removedMessages", removed);
        sendJson(exchange, 200, out);
    }

    private void handleActionsPoll(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, errorObj("Metodo nao permitido."));
            return;
        }
        if (!authorize(exchange)) {
            sendJson(exchange, 401, errorObj("Token de autorizacao invalido."));
            return;
        }
        if (actionBridge == null) {
            JsonObject empty = new JsonObject();
            empty.add("actions", new JsonArray());
            sendJson(exchange, 200, empty);
            return;
        }

        try {
            List<DiscordActionBridge.PendingAction> batch = actionBridge.pollActions(20_000L);
            JsonArray arr = new JsonArray();
            for (DiscordActionBridge.PendingAction action : batch) {
                JsonObject item = new JsonObject();
                item.addProperty("id", action.id());
                item.addProperty("type", action.type());
                item.add("payload", action.payload());
                arr.add(item);
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("actions", arr);
            sendJson(exchange, 200, out);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            out.add("actions", new JsonArray());
            sendJson(exchange, 200, out);
        }
    }

    private void handleActionResult(HttpExchange exchange) throws IOException {
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, errorObj("Metodo nao permitido."));
            return;
        }
        if (!authorize(exchange)) {
            sendJson(exchange, 401, errorObj("Token de autorizacao invalido."));
            return;
        }

        JsonObject body = parseJsonBody(exchange);
        if (body == null) {
            sendJson(exchange, 400, errorObj("JSON invalido."));
            return;
        }

        String id = getString(body, "id", "");
        boolean ok = body.has("ok") && !body.get("ok").isJsonNull() && body.get("ok").getAsBoolean();
        String message = getString(body, "message", ok ? "OK" : "Falha na acao.");
        JsonObject data = body.has("data") && body.get("data").isJsonObject()
                ? body.getAsJsonObject("data")
                : null;

        boolean matched = actionBridge != null && actionBridge.completeAction(id, ok, message, data);
        JsonObject out = new JsonObject();
        out.addProperty("success", true);
        out.addProperty("matched", matched);
        sendJson(exchange, 200, out);
    }

    private boolean checkOpForLinked(AccountLinkStore.LinkedAccount acc) {
        MinecraftServer srv = this.minecraftServer;
        if (srv == null) return false;
        int opLevel = GeminiConfig.OP_PERMISSION_LEVEL.get();
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        srv.execute(() -> {
            ServerPlayer online = srv.getPlayerList().getPlayer(acc.minecraftUuid());
            if (online != null) {
                future.complete(online.hasPermissions(opLevel));
            } else {
                future.complete(ServerToolExecutor.isOfflineOp(srv, acc.minecraftUuid(), acc.minecraftName(), opLevel));
            }
        });
        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean authorize(HttpExchange exchange) {
        String expected = GeminiConfig.BRIDGE_TOKEN.get();
        if (expected == null || expected.isBlank()) {
            return false;
        }
        String authHeader = exchange.getRequestHeaders().getFirst("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return false;
        }
        String provided = authHeader.substring("Bearer ".length()).trim();
        return MessageDigest.isEqual(
                expected.trim().getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static JsonObject parseJsonBody(HttpExchange exchange) throws IOException {
        try (InputStream is = exchange.getRequestBody()) {
            byte[] buf = is.readNBytes(MAX_REQUEST_BYTES + 1);
            if (buf.length > MAX_REQUEST_BYTES) {
                return null;
            }
            String text = new String(buf, StandardCharsets.UTF_8);
            if (text.isBlank()) {
                return new JsonObject();
            }
            JsonElement el = JsonParser.parseString(text);
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String getString(JsonObject obj, String key, String defaultVal) {
        if (obj.has(key) && !obj.get(key).isJsonNull()) {
            return obj.get(key).getAsString();
        }
        return defaultVal;
    }

    private static JsonObject errorObj(String message) {
        JsonObject obj = new JsonObject();
        obj.addProperty("success", false);
        obj.addProperty("error", message);
        return obj;
    }

    private static void sendJson(HttpExchange exchange, int status, JsonObject payload) throws IOException {
        byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}

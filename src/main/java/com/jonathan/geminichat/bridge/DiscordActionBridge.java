package com.jonathan.geminichat.bridge;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Thread-safe bidirectional action queue bridging the Minecraft Forge server to the
 * companion Discord bot over the existing local HTTP bridge (zero extra ports or tokens).
 * Supports instant long-polling delivery (&lt;5ms) for:
 * <ul>
 *     <li>Push-to-Talk microphone arming from Minecraft keybinds ({@code arm_ptt})</li>
 *     <li>Discord voice music control from Minecraft chat, commands, and Gemini tools ({@code discord_music})</li>
 *     <li>Stopping Gemini TTS playback ({@code stop_tts})</li>
 * </ul>
 */
public final class DiscordActionBridge {

    public static final long HEARTBEAT_TTL_MILLIS = 35_000L;

    public record PendingAction(String id, String type, JsonObject payload, long createdAtMs) {
    }

    public record ActionResult(boolean ok, String message, JsonObject data) {
        public static ActionResult success(String message, JsonObject data) {
            return new ActionResult(true, message != null ? message : "OK", data);
        }

        public static ActionResult fail(String message) {
            return new ActionResult(false, message != null ? message : "Erro desconhecido.", null);
        }
    }

    private final BlockingQueue<PendingAction> queue = new LinkedBlockingQueue<>();
    private final Map<String, CompletableFuture<ActionResult>> inFlight = new ConcurrentHashMap<>();
    private volatile long lastPollerHeartbeatMs = 0L;

    /**
     * Marks the Discord bot poller as currently alive and listening.
     */
    public void recordPollerHeartbeat() {
        this.lastPollerHeartbeatMs = System.currentTimeMillis();
    }

    /**
     * Returns {@code true} if the Discord bot has polled within the last {@value #HEARTBEAT_TTL_MILLIS}ms.
     */
    public boolean isBotConnected() {
        long last = this.lastPollerHeartbeatMs;
        return last > 0 && (System.currentTimeMillis() - last) <= HEARTBEAT_TTL_MILLIS;
    }

    /**
     * Enqueues an action for the Discord bot and returns a future completed when the bot replies
     * via {@link #completeAction(String, boolean, String, JsonObject)} or on timeout.
     */
    public CompletableFuture<ActionResult> dispatch(String type, JsonObject payload, long timeoutSeconds) {
        if (!isBotConnected()) {
            return CompletableFuture.completedFuture(ActionResult.fail(
                    "Bot do Discord nao esta conectado a ponte (verifique se o bot v2.4.0+ esta rodando com 'npm start')."
            ));
        }

        String id = UUID.randomUUID().toString();
        JsonObject safePayload = payload != null ? payload.deepCopy() : new JsonObject();
        PendingAction action = new PendingAction(id, type, safePayload, System.currentTimeMillis());

        CompletableFuture<ActionResult> future = new CompletableFuture<>();
        inFlight.put(id, future);

        long safeTimeout = Math.max(2L, timeoutSeconds);
        future.completeOnTimeout(
                ActionResult.fail("O bot do Discord demorou demais para responder a acao '" + type + "'."),
                safeTimeout,
                TimeUnit.SECONDS
        );
        future.whenComplete((res, err) -> inFlight.remove(id));

        queue.offer(action);
        return future;
    }

    /**
     * Long-polls for pending actions up to {@code waitMillis}. Returns immediately as soon as
     * at least one action is available, or an empty list if none arrive before timeout.
     */
    public List<PendingAction> pollActions(long waitMillis) throws InterruptedException {
        recordPollerHeartbeat();
        List<PendingAction> batch = new ArrayList<>();
        queue.drainTo(batch, 10);
        if (!batch.isEmpty()) {
            return batch;
        }

        long safeWait = Math.max(50L, Math.min(waitMillis, 25_000L));
        PendingAction first = queue.poll(safeWait, TimeUnit.MILLISECONDS);
        recordPollerHeartbeat();
        if (first != null) {
            batch.add(first);
            queue.drainTo(batch, 9);
        }
        return batch;
    }

    /**
     * Completes an in-flight action with the result reported by the Discord bot.
     */
    public boolean completeAction(String id, boolean ok, String message, JsonObject data) {
        if (id == null || id.isBlank()) {
            return false;
        }
        CompletableFuture<ActionResult> future = inFlight.remove(id);
        if (future == null) {
            return false;
        }
        future.complete(new ActionResult(ok, message != null ? message : (ok ? "OK" : "Falha"), data));
        return true;
    }

    public int pendingCount() {
        return inFlight.size();
    }

    public void shutdown() {
        queue.clear();
        for (Map.Entry<String, CompletableFuture<ActionResult>> entry : inFlight.entrySet()) {
            entry.getValue().complete(ActionResult.fail("Servidor Minecraft encerrando."));
        }
        inFlight.clear();
    }
}

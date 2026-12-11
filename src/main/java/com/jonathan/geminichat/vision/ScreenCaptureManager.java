package com.jonathan.geminichat.vision;

import com.jonathan.geminichat.network.GeminiNetwork;
import com.jonathan.geminichat.network.RequestScreenCapturePacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Server-side coordinator for optional client screenshot captures.
 * Tracks which connected clients have the optional Gemini Chat mod installed,
 * enforces per-player privacy opt-outs, and reassembles chunked JPEG frames safely.
 */
public final class ScreenCaptureManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(ScreenCaptureManager.class);
    public static final int MAX_CHUNKS = 32;
    public static final int MAX_TOTAL_BYTES = 700 * 1024; // 700 KB cap

    public record CaptureResult(boolean success, byte[] jpegBytes, int width, int height, String error) {
        public static CaptureResult ok(byte[] jpegBytes, int width, int height) {
            return new CaptureResult(true, jpegBytes, width, height, null);
        }

        public static CaptureResult fail(String error) {
            return new CaptureResult(false, null, 0, 0, error);
        }
    }

    private static final class PendingCapture {
        final UUID playerUuid;
        final CompletableFuture<CaptureResult> future = new CompletableFuture<>();
        byte[][] chunks;
        int receivedChunks;
        int totalBytes;
        int width;
        int height;

        PendingCapture(UUID playerUuid) {
            this.playerUuid = playerUuid;
        }
    }

    private final Map<UUID, Boolean> clientScreenCapable = new ConcurrentHashMap<>();
    private final Set<UUID> serverOptOutPlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, PendingCapture> pendingByRequestId = new ConcurrentHashMap<>();
    private final Set<UUID> inFlightPlayers = ConcurrentHashMap.newKeySet();

    public void registerClientCapabilities(UUID playerUuid, boolean screenCaptureEnabled) {
        clientScreenCapable.put(playerUuid, screenCaptureEnabled);
        LOGGER.info("Cliente {} anunciou suporte opcional de captura de tela: {}", playerUuid, screenCaptureEnabled);
    }

    public void onPlayerLogout(UUID playerUuid) {
        clientScreenCapable.remove(playerUuid);
        inFlightPlayers.remove(playerUuid);
        pendingByRequestId.entrySet().removeIf(entry -> {
            if (entry.getValue().playerUuid.equals(playerUuid)) {
                entry.getValue().future.complete(CaptureResult.fail("Jogador desconectou durante a captura de tela."));
                return true;
            }
            return false;
        });
    }

    public boolean hasClientModInstalled(UUID playerUuid) {
        return clientScreenCapable.containsKey(playerUuid);
    }

    public boolean isClientCapable(UUID playerUuid) {
        return Boolean.TRUE.equals(clientScreenCapable.get(playerUuid));
    }

    public boolean isServerOptedOut(UUID playerUuid) {
        return serverOptOutPlayers.contains(playerUuid);
    }

    public void setServerOptOut(UUID playerUuid, boolean optOut) {
        if (optOut) {
            serverOptOutPlayers.add(playerUuid);
        } else {
            serverOptOutPlayers.remove(playerUuid);
        }
    }

    public boolean canCaptureFor(UUID playerUuid) {
        return isClientCapable(playerUuid) && !isServerOptedOut(playerUuid);
    }

    /**
     * Requests a screenshot from an online player's optional client mod and blocks the worker thread
     * until it arrives or times out. Must NOT be called on the server main thread!
     */
    public CaptureResult requestScreenshot(
            ServerPlayer player,
            String reason,
            int maxWidth,
            float jpegQuality,
            int timeoutSeconds
    ) {
        UUID playerUuid = player.getUUID();
        if (!hasClientModInstalled(playerUuid)) {
            return CaptureResult.fail(
                    "O jogador nao tem o mod opcional Gemini Chat instalado no cliente Minecraft. "
                            + "Use 'look_at_target' para visao 3D do servidor ou peca para o jogador enviar um print no Discord "
                            + "ou colocar o mesmo .jar do mod na pasta mods/ do cliente."
            );
        }
        if (!isClientCapable(playerUuid)) {
            return CaptureResult.fail("O jogador desativou a captura de tela nas configuracoes do cliente.");
        }
        if (isServerOptedOut(playerUuid)) {
            return CaptureResult.fail("O jogador desativou a captura de tela usando '/gemini vision off'.");
        }
        if (!inFlightPlayers.add(playerUuid)) {
            return CaptureResult.fail("Ja existe uma captura de tela em andamento para este jogador.");
        }

        UUID requestId = UUID.randomUUID();
        PendingCapture pending = new PendingCapture(playerUuid);
        pendingByRequestId.put(requestId, pending);

        try {
            RequestScreenCapturePacket packet = new RequestScreenCapturePacket(
                    requestId,
                    reason != null ? reason : "Consulta visual do Gemini",
                    maxWidth,
                    jpegQuality
            );
            player.getServer().execute(() -> {
                ServerPlayer online = player.getServer().getPlayerList().getPlayer(playerUuid);
                if (online == null) {
                    pending.future.complete(CaptureResult.fail("Jogador ficou offline."));
                } else {
                    GeminiNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> online), packet);
                }
            });

            return pending.future.get(Math.max(3, timeoutSeconds), TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            return CaptureResult.fail("Tempo esgotado aguardando a captura de tela do cliente.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return CaptureResult.fail("Captura de tela interrompida.");
        } catch (Exception e) {
            return CaptureResult.fail("Erro ao capturar tela do cliente: " + e.getMessage());
        } finally {
            pendingByRequestId.remove(requestId);
            inFlightPlayers.remove(playerUuid);
        }
    }

    /**
     * Handles an incoming screenshot chunk packet from a client (called from Forge network handler).
     */
    public void handleChunk(
            UUID senderUuid,
            UUID requestId,
            int chunkIndex,
            int totalChunks,
            boolean accepted,
            String errorMessage,
            int width,
            int height,
            byte[] data
    ) {
        PendingCapture pending = pendingByRequestId.get(requestId);
        if (pending == null || !pending.playerUuid.equals(senderUuid)) {
            return;
        }

        synchronized (pending) {
            if (pending.future.isDone()) {
                return;
            }
            if (!accepted) {
                pending.future.complete(CaptureResult.fail(
                        errorMessage != null && !errorMessage.isBlank()
                                ? errorMessage
                                : "Captura de tela recusada pelo cliente."
                ));
                return;
            }
            if (totalChunks <= 0 || totalChunks > MAX_CHUNKS || chunkIndex < 0 || chunkIndex >= totalChunks) {
                pending.future.complete(CaptureResult.fail("Pacote de captura invalido (chunks fora do limite)."));
                return;
            }
            if (data == null || data.length == 0) {
                pending.future.complete(CaptureResult.fail("Chunk de captura vazio."));
                return;
            }

            if (pending.chunks == null) {
                pending.chunks = new byte[totalChunks][];
                pending.width = width;
                pending.height = height;
            } else if (pending.chunks.length != totalChunks) {
                pending.future.complete(CaptureResult.fail("Inconsistencia no total de chunks da captura."));
                return;
            }

            if (pending.chunks[chunkIndex] == null) {
                pending.totalBytes += data.length;
                if (pending.totalBytes > MAX_TOTAL_BYTES) {
                    pending.future.complete(CaptureResult.fail("Captura de tela excedeu o tamanho maximo permitido."));
                    return;
                }
                pending.chunks[chunkIndex] = data;
                pending.receivedChunks++;
            }

            if (pending.receivedChunks == totalChunks) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(pending.totalBytes);
                for (byte[] chunk : pending.chunks) {
                    if (chunk == null) {
                        pending.future.complete(CaptureResult.fail("Falha ao remontar captura de tela."));
                        return;
                    }
                    out.write(chunk, 0, chunk.length);
                }
                pending.future.complete(CaptureResult.ok(out.toByteArray(), pending.width, pending.height));
            }
        }
    }

    public void shutdown() {
        for (PendingCapture p : pendingByRequestId.values()) {
            p.future.complete(CaptureResult.fail("Servidor encerrando."));
        }
        pendingByRequestId.clear();
        inFlightPlayers.clear();
        clientScreenCapable.clear();
    }
}

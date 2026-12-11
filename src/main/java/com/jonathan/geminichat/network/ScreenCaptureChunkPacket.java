package com.jonathan.geminichat.network;

import com.jonathan.geminichat.GeminiChatMod;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Sent from an optional Gemini Chat client back to the server containing one chunk of a compressed JPEG screenshot,
 * or a refusal/error notification if {@code accepted == false}.
 */
public record ScreenCaptureChunkPacket(
        UUID requestId,
        int chunkIndex,
        int totalChunks,
        boolean accepted,
        String errorMessage,
        int width,
        int height,
        byte[] data
) {
    public static final int MAX_CHUNK_BYTES = 24 * 1024;

    public static void encode(ScreenCaptureChunkPacket packet, FriendlyByteBuf buf) {
        buf.writeUUID(packet.requestId);
        buf.writeVarInt(packet.chunkIndex);
        buf.writeVarInt(packet.totalChunks);
        buf.writeBoolean(packet.accepted);
        buf.writeUtf(packet.errorMessage != null ? packet.errorMessage : "", 256);
        buf.writeVarInt(packet.width);
        buf.writeVarInt(packet.height);
        byte[] safeData = packet.data != null ? packet.data : new byte[0];
        buf.writeByteArray(safeData);
    }

    public static ScreenCaptureChunkPacket decode(FriendlyByteBuf buf) {
        UUID requestId = buf.readUUID();
        int chunkIndex = buf.readVarInt();
        int totalChunks = buf.readVarInt();
        boolean accepted = buf.readBoolean();
        String errorMessage = buf.readUtf(256);
        int width = buf.readVarInt();
        int height = buf.readVarInt();
        byte[] data = buf.readByteArray(MAX_CHUNK_BYTES + 1024);
        return new ScreenCaptureChunkPacket(requestId, chunkIndex, totalChunks, accepted, errorMessage, width, height, data);
    }

    public static void handle(ScreenCaptureChunkPacket packet, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer sender = ctx.getSender();
            if (sender != null && GeminiChatMod.getScreenCaptureManager() != null) {
                GeminiChatMod.getScreenCaptureManager().handleChunk(
                        sender.getUUID(),
                        packet.requestId,
                        packet.chunkIndex,
                        packet.totalChunks,
                        packet.accepted,
                        packet.errorMessage,
                        packet.width,
                        packet.height,
                        packet.data
                );
            }
        });
        ctx.setPacketHandled(true);
    }
}

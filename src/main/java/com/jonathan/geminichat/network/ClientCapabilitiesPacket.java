package com.jonathan.geminichat.network;

import com.jonathan.geminichat.GeminiChatMod;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Sent from an optional Gemini Chat client to the server to announce whether screen capture is allowed.
 */
public record ClientCapabilitiesPacket(boolean screenCaptureEnabled) {

    public static void encode(ClientCapabilitiesPacket packet, FriendlyByteBuf buf) {
        buf.writeBoolean(packet.screenCaptureEnabled);
    }

    public static ClientCapabilitiesPacket decode(FriendlyByteBuf buf) {
        return new ClientCapabilitiesPacket(buf.readBoolean());
    }

    public static void handle(ClientCapabilitiesPacket packet, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer sender = ctx.getSender();
            if (sender != null && GeminiChatMod.getScreenCaptureManager() != null) {
                GeminiChatMod.getScreenCaptureManager().registerClientCapabilities(
                        sender.getUUID(),
                        packet.screenCaptureEnabled
                );
            }
        });
        ctx.setPacketHandled(true);
    }
}

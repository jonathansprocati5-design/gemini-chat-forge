package com.jonathan.geminichat.network;

import com.jonathan.geminichat.GeminiChatMod;
import com.jonathan.geminichat.chat.GeminiService;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Sent from an optional Gemini Chat client when the player presses the in-game
 * Push-to-Talk hotkey (default F8 / F9) to arm their Discord microphone without Alt-Tabbing.
 */
public record PttArmRequestPacket(boolean isPrivate) {

    public static void encode(PttArmRequestPacket packet, FriendlyByteBuf buf) {
        buf.writeBoolean(packet.isPrivate);
    }

    public static PttArmRequestPacket decode(FriendlyByteBuf buf) {
        return new PttArmRequestPacket(buf.readBoolean());
    }

    public static void handle(PttArmRequestPacket packet, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            ServerPlayer sender = ctx.getSender();
            GeminiService service = GeminiChatMod.getGeminiService();
            if (sender != null && service != null) {
                service.requestDiscordPttArm(sender, packet.isPrivate);
            }
        });
        ctx.setPacketHandled(true);
    }
}

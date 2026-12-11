package com.jonathan.geminichat.network;

import com.jonathan.geminichat.client.ClientScreenCapturer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Sent from the server to an optional Gemini Chat client to request a screenshot of the Minecraft window.
 */
public record RequestScreenCapturePacket(UUID requestId, String reason, int maxWidth, float jpegQuality) {

    public static void encode(RequestScreenCapturePacket packet, FriendlyByteBuf buf) {
        buf.writeUUID(packet.requestId);
        buf.writeUtf(packet.reason != null ? packet.reason : "", 256);
        buf.writeInt(packet.maxWidth);
        buf.writeFloat(packet.jpegQuality);
    }

    public static RequestScreenCapturePacket decode(FriendlyByteBuf buf) {
        UUID requestId = buf.readUUID();
        String reason = buf.readUtf(256);
        int maxWidth = buf.readInt();
        float jpegQuality = buf.readFloat();
        return new RequestScreenCapturePacket(requestId, reason, maxWidth, jpegQuality);
    }

    public static void handle(RequestScreenCapturePacket packet, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                ClientScreenCapturer.handleCaptureRequest(packet)
        ));
        ctx.setPacketHandled(true);
    }
}

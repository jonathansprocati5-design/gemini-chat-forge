package com.jonathan.geminichat.network;

import com.jonathan.geminichat.GeminiChatMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;

/**
 * Optional Forge {@link SimpleChannel} used for client-to-server screen capture capabilities.
 * Accepts missing/any protocol version on both ends so vanilla or modpack clients without
 * this mod installed can still join the server seamlessly.
 */
public final class GeminiNetwork {
    public static final String PROTOCOL_VERSION = "2";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(GeminiChatMod.MOD_ID, "main"),
            () -> PROTOCOL_VERSION,
            version -> true,
            version -> true
    );

    private static boolean registered = false;

    private GeminiNetwork() {
    }

    public static synchronized void register() {
        if (registered) {
            return;
        }
        int id = 0;

        CHANNEL.registerMessage(
                id++,
                ClientCapabilitiesPacket.class,
                ClientCapabilitiesPacket::encode,
                ClientCapabilitiesPacket::decode,
                ClientCapabilitiesPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );

        CHANNEL.registerMessage(
                id++,
                RequestScreenCapturePacket.class,
                RequestScreenCapturePacket::encode,
                RequestScreenCapturePacket::decode,
                RequestScreenCapturePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT)
        );

        CHANNEL.registerMessage(
                id++,
                ScreenCaptureChunkPacket.class,
                ScreenCaptureChunkPacket::encode,
                ScreenCaptureChunkPacket::decode,
                ScreenCaptureChunkPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );

        CHANNEL.registerMessage(
                id++,
                PttArmRequestPacket.class,
                PttArmRequestPacket::encode,
                PttArmRequestPacket::decode,
                PttArmRequestPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER)
        );

        registered = true;
    }
}

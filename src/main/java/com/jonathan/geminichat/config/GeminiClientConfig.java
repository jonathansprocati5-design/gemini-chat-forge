package com.jonathan.geminichat.config;

import net.minecraftforge.common.ForgeConfigSpec;

/**
 * Optional client-side privacy configuration stored in {@code config/geminichat-client.toml}.
 * Loaded strictly on physical clients when the player chooses to install this mod locally.
 */
public final class GeminiClientConfig {
    public static final String CLIENT_CONFIG_FILE_NAME = "geminichat-client.toml";

    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.BooleanValue ALLOW_SCREEN_CAPTURE;
    public static final ForgeConfigSpec.BooleanValue SHOW_CAPTURE_NOTIFICATION;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();

        builder.comment("Configuracoes de privacidade do cliente Gemini Chat").push("vision");
        ALLOW_SCREEN_CAPTURE = builder
                .comment("Se true, permite que o servidor solicite uma captura da janela do Minecraft quando voce fizer perguntas visuais ao Gemini.")
                .define("allowScreenCapture", true);
        SHOW_CAPTURE_NOTIFICATION = builder
                .comment("Se true, mostra um aviso na tela toda vez que o Gemini capturar sua tela do Minecraft.")
                .define("showCaptureNotification", true);
        builder.pop();

        SPEC = builder.build();
    }

    private GeminiClientConfig() {
    }

    public static void setAllowScreenCapture(boolean allow) {
        ALLOW_SCREEN_CAPTURE.set(allow);
        ALLOW_SCREEN_CAPTURE.save();
    }
}

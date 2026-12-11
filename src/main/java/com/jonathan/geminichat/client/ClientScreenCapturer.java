package com.jonathan.geminichat.client;

import com.jonathan.geminichat.config.GeminiClientConfig;
import com.jonathan.geminichat.network.GeminiNetwork;
import com.jonathan.geminichat.network.RequestScreenCapturePacket;
import com.jonathan.geminichat.network.ScreenCaptureChunkPacket;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FastColor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Iterator;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Client-only handler for capturing the Minecraft framebuffer on demand, downscaling it,
 * encoding to JPEG off the render thread, and streaming chunks back to the server.
 * Never referenced directly by server code except behind {@code DistExecutor.unsafeRunWhenOn(Dist.CLIENT, ...)}.
 */
public final class ClientScreenCapturer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientScreenCapturer.class);

    private static final ExecutorService ENCODE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "GeminiChat-ScreenEncoder");
        t.setDaemon(true);
        return t;
    });

    private ClientScreenCapturer() {
    }

    public static void handleCaptureRequest(RequestScreenCapturePacket request) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return;
        }

        if (!GeminiClientConfig.ALLOW_SCREEN_CAPTURE.get()) {
            sendRefusal(request.requestId(), "Captura de tela desativada nas configuracoes do cliente (/geminiclient vision on).");
            return;
        }

        if (GeminiClientConfig.SHOW_CAPTURE_NOTIFICATION.get()) {
            mc.player.displayClientMessage(
                    Component.literal("[Gemini] Capturando sua tela do Minecraft...").withStyle(ChatFormatting.AQUA),
                    true
            );
        }

        try (NativeImage nativeImage = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            int srcWidth = nativeImage.getWidth();
            int srcHeight = nativeImage.getHeight();
            int[] rgbPixels = new int[srcWidth * srcHeight];

            for (int y = 0; y < srcHeight; y++) {
                int rowOffset = y * srcWidth;
                for (int x = 0; x < srcWidth; x++) {
                    int abgr = nativeImage.getPixelRGBA(x, y);
                    int r = FastColor.ABGR32.red(abgr);
                    int g = FastColor.ABGR32.green(abgr);
                    int b = FastColor.ABGR32.blue(abgr);
                    rgbPixels[rowOffset + x] = (r << 16) | (g << 8) | b;
                }
            }

            int maxWidth = Math.max(320, Math.min(1920, request.maxWidth()));
            float quality = Math.max(0.30F, Math.min(0.95F, request.jpegQuality()));

            ENCODE_EXECUTOR.submit(() -> encodeAndSend(
                    request.requestId(),
                    rgbPixels,
                    srcWidth,
                    srcHeight,
                    maxWidth,
                    quality
            ));
        } catch (Exception e) {
            LOGGER.warn("Falha ao capturar tela do Minecraft", e);
            sendRefusal(request.requestId(), "Erro ao capturar framebuffer no cliente: " + e.getMessage());
        }
    }

    private static void encodeAndSend(
            UUID requestId,
            int[] rgbPixels,
            int srcWidth,
            int srcHeight,
            int maxWidth,
            float jpegQuality
    ) {
        try {
            BufferedImage fullImage = new BufferedImage(srcWidth, srcHeight, BufferedImage.TYPE_INT_RGB);
            fullImage.setRGB(0, 0, srcWidth, srcHeight, rgbPixels, 0, srcWidth);

            BufferedImage targetImage = fullImage;
            int outWidth = srcWidth;
            int outHeight = srcHeight;
            if (srcWidth > maxWidth) {
                double scale = (double) maxWidth / (double) srcWidth;
                outWidth = maxWidth;
                outHeight = Math.max(1, (int) Math.round(srcHeight * scale));
                BufferedImage scaled = new BufferedImage(outWidth, outHeight, BufferedImage.TYPE_INT_RGB);
                Graphics2D g2d = scaled.createGraphics();
                try {
                    g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g2d.drawImage(fullImage, 0, 0, outWidth, outHeight, null);
                } finally {
                    g2d.dispose();
                }
                targetImage = scaled;
            }

            byte[] jpegBytes = encodeJpeg(targetImage, jpegQuality);
            int chunkSize = ScreenCaptureChunkPacket.MAX_CHUNK_BYTES;
            int totalChunks = Math.max(1, (jpegBytes.length + chunkSize - 1) / chunkSize);

            for (int i = 0; i < totalChunks; i++) {
                int start = i * chunkSize;
                int end = Math.min(jpegBytes.length, start + chunkSize);
                byte[] slice = Arrays.copyOfRange(jpegBytes, start, end);
                GeminiNetwork.CHANNEL.sendToServer(new ScreenCaptureChunkPacket(
                        requestId,
                        i,
                        totalChunks,
                        true,
                        "",
                        outWidth,
                        outHeight,
                        slice
                ));
            }
        } catch (Exception e) {
            LOGGER.warn("Falha ao codificar/enviar captura de tela", e);
            sendRefusal(requestId, "Erro ao codificar captura de tela: " + e.getMessage());
        }
    }

    private static byte[] encodeJpeg(BufferedImage image, float quality) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64 * 1024);
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            ImageIO.write(image, "jpg", baos);
            return baos.toByteArray();
        }

        ImageWriter writer = writers.next();
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(baos)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return baos.toByteArray();
    }

    private static void sendRefusal(UUID requestId, String reason) {
        GeminiNetwork.CHANNEL.sendToServer(new ScreenCaptureChunkPacket(
                requestId,
                0,
                1,
                false,
                reason,
                0,
                0,
                new byte[0]
        ));
    }
}

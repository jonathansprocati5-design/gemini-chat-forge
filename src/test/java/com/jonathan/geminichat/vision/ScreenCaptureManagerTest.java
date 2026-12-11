package com.jonathan.geminichat.vision;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ScreenCaptureManagerTest {

    @Test
    void tracksClientCapabilitiesAndOptOut() {
        ScreenCaptureManager mgr = new ScreenCaptureManager();
        UUID player = UUID.randomUUID();

        assertFalse(mgr.hasClientModInstalled(player));
        assertFalse(mgr.canCaptureFor(player));

        mgr.registerClientCapabilities(player, true);
        assertTrue(mgr.hasClientModInstalled(player));
        assertTrue(mgr.canCaptureFor(player));

        mgr.setServerOptOut(player, true);
        assertFalse(mgr.canCaptureFor(player));

        mgr.setServerOptOut(player, false);
        assertTrue(mgr.canCaptureFor(player));

        mgr.onPlayerLogout(player);
        assertFalse(mgr.hasClientModInstalled(player));
    }

    @Test
    @SuppressWarnings("unchecked")
    void reassemblesMultiChunkPayloadAndRejectsWrongSender() throws Exception {
        ScreenCaptureManager mgr = new ScreenCaptureManager();
        UUID player = UUID.randomUUID();
        UUID impostor = UUID.randomUUID();
        UUID reqId = UUID.randomUUID();

        // Inject a PendingCapture directly to test chunk assembly without a live MinecraftServer
        Field mapField = ScreenCaptureManager.class.getDeclaredField("pendingByRequestId");
        mapField.setAccessible(true);
        Map<UUID, Object> pendingMap = (Map<UUID, Object>) mapField.get(mgr);

        Class<?> pendingClass = Class.forName("com.jonathan.geminichat.vision.ScreenCaptureManager$PendingCapture");
        var ctor = pendingClass.getDeclaredConstructor(UUID.class);
        ctor.setAccessible(true);
        Object pending = ctor.newInstance(player);
        pendingMap.put(reqId, pending);

        byte[] part0 = "hello-".getBytes(StandardCharsets.UTF_8);
        byte[] part1 = "jpeg-world".getBytes(StandardCharsets.UTF_8);

        // Wrong sender is ignored
        mgr.handleChunk(impostor, reqId, 0, 2, true, "", 640, 360, part0);

        // Correct sender delivers out of order
        mgr.handleChunk(player, reqId, 1, 2, true, "", 640, 360, part1);
        mgr.handleChunk(player, reqId, 0, 2, true, "", 640, 360, part0);

        Field futureField = pendingClass.getDeclaredField("future");
        futureField.setAccessible(true);
        @SuppressWarnings("unchecked")
        var future = (java.util.concurrent.CompletableFuture<ScreenCaptureManager.CaptureResult>) futureField.get(pending);
        assertTrue(future.isDone());

        ScreenCaptureManager.CaptureResult result = future.get();
        assertTrue(result.success());
        assertEquals(640, result.width());
        assertEquals(360, result.height());
        assertEquals("hello-jpeg-world", new String(result.jpegBytes(), StandardCharsets.UTF_8));
    }
}

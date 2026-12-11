package com.jonathan.geminichat.vision;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RaycastVisionTest {

    @Test
    void computesRelativeDirectionsAccurately() {
        Vec3 origin = new Vec3(0, 64, 0);
        Vec3 lookSouth = new Vec3(0, 0, 1); // +Z

        assertEquals("frente", RaycastVision.computeRelativeDirection(origin, lookSouth, new Vec3(0, 64, 5)));
        assertEquals("atras", RaycastVision.computeRelativeDirection(origin, lookSouth, new Vec3(0, 64, -5)));
        // Right vector for look=(0,0,1) is (-1, 0, 0) (West when facing South)
        assertEquals("direita", RaycastVision.computeRelativeDirection(origin, lookSouth, new Vec3(-5, 64, 0)));
        assertEquals("esquerda", RaycastVision.computeRelativeDirection(origin, lookSouth, new Vec3(5, 64, 0)));
        assertEquals("acima", RaycastVision.computeRelativeDirection(origin, lookSouth, new Vec3(0, 70, 0)));
    }
}

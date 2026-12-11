package com.jonathan.geminichat.vision;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.jonathan.geminichat.context.GameContextCollector;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure server-side 3D vision using Minecraft's block and entity raycasting plus a nearby entity scan.
 * Works for every player without requiring any client-side mod installation.
 */
public final class RaycastVision {

    private RaycastVision() {
    }

    /**
     * Inspects what the player is currently aiming at and what entities are nearby.
     * Must be invoked on the server main thread.
     */
    public static JsonObject inspectPlayerView(ServerPlayer player, double maxDistance, double nearbyRadius) {
        ServerLevel level = player.serverLevel();
        double range = Math.max(4.0, Math.min(64.0, maxDistance));
        double radius = Math.max(4.0, Math.min(48.0, nearbyRadius));

        Vec3 eyePos = player.getEyePosition(1.0F);
        Vec3 lookVec = player.getViewVector(1.0F);
        Vec3 endPos = eyePos.add(lookVec.scale(range));

        BlockHitResult blockHit = level.clip(new ClipContext(
                eyePos,
                endPos,
                ClipContext.Block.OUTLINE,
                ClipContext.Fluid.ANY,
                player
        ));

        double blockDistSq = blockHit.getType() != HitResult.Type.MISS
                ? eyePos.distanceToSqr(blockHit.getLocation())
                : range * range;

        AABB searchBox = player.getBoundingBox().expandTowards(lookVec.scale(range)).inflate(1.5);
        EntityHitResult entityHit = ProjectileUtil.getEntityHitResult(
                level,
                player,
                eyePos,
                endPos,
                searchBox,
                entity -> !entity.isSpectator() && entity.isPickable() && entity != player
        );

        double entityDistSq = entityHit != null
                ? eyePos.distanceToSqr(entityHit.getLocation())
                : Double.MAX_VALUE;

        JsonObject root = new JsonObject();
        root.addProperty("player", player.getGameProfile().getName());
        root.addProperty("dimension", level.dimension().location().toString());
        root.addProperty("yaw", round1(player.getYRot()));
        root.addProperty("pitch", round1(player.getXRot()));
        root.addProperty("facingCardinal", player.getDirection().getName());

        if (entityHit != null && entityDistSq <= blockDistSq) {
            root.addProperty("targetType", "entity");
            root.add("targetEntity", describeEntity(entityHit.getEntity(), Math.sqrt(entityDistSq), eyePos, lookVec));
            if (blockHit.getType() == HitResult.Type.BLOCK) {
                root.add("blockBehindTarget", describeBlock(level, blockHit, Math.sqrt(blockDistSq)));
            }
        } else if (blockHit.getType() == HitResult.Type.BLOCK) {
            root.addProperty("targetType", "block");
            root.add("targetBlock", describeBlock(level, blockHit, Math.sqrt(blockDistSq)));
        } else {
            root.addProperty("targetType", "sky_or_nothing");
            root.addProperty("note", "Jogador olhando para o ceu ou nada dentro de " + round1(range) + " blocos.");
        }

        // Scan nearby entities (mobs, zombies, players, vehicles, etc.)
        AABB nearbyBox = player.getBoundingBox().inflate(radius);
        List<Entity> candidates = new ArrayList<>(level.getEntities(player, nearbyBox,
                e -> !e.isSpectator() && !(e instanceof ItemEntity) && e.isAlive()));
        candidates.sort(Comparator.comparingDouble(e -> e.distanceToSqr(player)));

        JsonArray nearbyArray = new JsonArray();
        int limit = Math.min(12, candidates.size());
        for (int i = 0; i < limit; i++) {
            Entity e = candidates.get(i);
            double dist = Math.sqrt(e.distanceToSqr(player));
            nearbyArray.add(describeEntity(e, dist, eyePos, lookVec));
        }
        root.addProperty("nearbyEntityTotal", candidates.size());
        root.add("nearbyEntities", nearbyArray);

        return root;
    }

    private static JsonObject describeBlock(ServerLevel level, BlockHitResult hit, double distance) {
        BlockPos pos = hit.getBlockPos();
        BlockState state = level.getBlockState(pos);
        ResourceLocation blockKey = ForgeRegistries.BLOCKS.getKey(state.getBlock());

        JsonObject obj = new JsonObject();
        obj.addProperty("id", blockKey != null ? blockKey.toString() : "unknown");
        obj.addProperty("name", state.getBlock().getName().getString());
        obj.addProperty("distance", round1(distance));
        obj.addProperty("hitFace", hit.getDirection().getName());

        JsonObject coords = new JsonObject();
        coords.addProperty("x", pos.getX());
        coords.addProperty("y", pos.getY());
        coords.addProperty("z", pos.getZ());
        obj.add("position", coords);

        if (!state.getProperties().isEmpty()) {
            JsonObject props = new JsonObject();
            int count = 0;
            for (Property<?> prop : state.getProperties()) {
                if (count++ >= 8) break;
                props.addProperty(prop.getName(), state.getValue(prop).toString());
            }
            obj.add("properties", props);
        }

        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (blockEntity != null) {
            ResourceLocation beKey = ForgeRegistries.BLOCK_ENTITY_TYPES.getKey(blockEntity.getType());
            if (beKey != null) {
                obj.addProperty("blockEntityType", beKey.toString());
            }
            if (blockEntity instanceof Container container) {
                int occupied = 0;
                for (int i = 0; i < container.getContainerSize(); i++) {
                    if (!container.getItem(i).isEmpty()) {
                        occupied++;
                    }
                }
                obj.addProperty("containerSlotsUsed", occupied + "/" + container.getContainerSize());
            }
        }

        return obj;
    }

    private static JsonObject describeEntity(Entity entity, double distance, Vec3 viewerPos, Vec3 viewerLook) {
        ResourceLocation entityKey = ForgeRegistries.ENTITY_TYPES.getKey(entity.getType());

        JsonObject obj = new JsonObject();
        obj.addProperty("id", entityKey != null ? entityKey.toString() : "unknown");
        obj.addProperty("name", entity.getDisplayName().getString());
        obj.addProperty("distance", round1(distance));
        obj.addProperty("relativeDirection", computeRelativeDirection(viewerPos, viewerLook, entity.position()));

        BlockPos pos = entity.blockPosition();
        JsonObject coords = new JsonObject();
        coords.addProperty("x", pos.getX());
        coords.addProperty("y", pos.getY());
        coords.addProperty("z", pos.getZ());
        obj.add("position", coords);

        if (entity instanceof LivingEntity living) {
            obj.addProperty("health", round1(living.getHealth()));
            obj.addProperty("maxHealth", round1(living.getMaxHealth()));
            obj.addProperty("armor", living.getArmorValue());
            if (!living.getMainHandItem().isEmpty()) {
                obj.addProperty("mainHand", GameContextCollector.describeItemStack(living.getMainHandItem()));
            }
        }

        return obj;
    }

    static String computeRelativeDirection(Vec3 viewerPos, Vec3 viewerLook, Vec3 targetPos) {
        double dx = targetPos.x - viewerPos.x;
        double dz = targetPos.z - viewerPos.z;
        double horizLen = Math.hypot(dx, dz);
        if (horizLen < 0.001) {
            return targetPos.y >= viewerPos.y ? "acima" : "abaixo";
        }
        double fx = viewerLook.x;
        double fz = viewerLook.z;
        double fLen = Math.hypot(fx, fz);
        if (fLen < 0.001) {
            return "perto";
        }
        dx /= horizLen;
        dz /= horizLen;
        fx /= fLen;
        fz /= fLen;

        double forwardDot = dx * fx + dz * fz;
        // In Minecraft coordinates (right-handed Y-up: +X east, +Z south), right vector is (-fz, fx)
        double rightDot = dx * (-fz) + dz * fx;

        if (forwardDot > 0.5) return "frente";
        if (forwardDot < -0.5) return "atras";
        return rightDot >= 0 ? "direita" : "esquerda";
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}

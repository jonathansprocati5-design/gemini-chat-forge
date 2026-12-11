package com.jonathan.geminichat.context;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.forgespi.language.IModInfo;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Collects live Minecraft Forge 1.20.1 server and player context (including modded items/NBT).
 * All methods touching world/player state must be invoked on the server main thread.
 */
public final class GameContextCollector {

    private GameContextCollector() {
    }

    /**
     * Produces a compact text snapshot of the player's current game state to prepend to prompts.
     */
    public static String collectPlayerContextSummary(ServerPlayer player, int opPermissionLevel) {
        MinecraftServer server = player.getServer();
        ServerLevel level = player.serverLevel();
        BlockPos pos = player.blockPosition();

        String dimension = level.dimension().location().toString();
        String biome = level.getBiome(pos).unwrapKey()
                .map(key -> key.location().toString())
                .orElse("desconhecido");

        long dayTime = level.getDayTime();
        long day = dayTime / 24000L;
        long timeOfDay = dayTime % 24000L;
        String period = describePeriod(timeOfDay);
        String weather = level.isThundering() ? "tempestade" : (level.isRaining() ? "chuva" : "limpo");

        StringBuilder sb = new StringBuilder();
        sb.append("[Contexto atual do jogo]\n");
        sb.append("- Jogador: ").append(player.getGameProfile().getName());
        sb.append(" (OP: ").append(player.hasPermissions(opPermissionLevel) ? "sim" : "nao");
        sb.append(", Modo: ").append(player.gameMode.getGameModeForPlayer().getName()).append(")\n");
        sb.append("- Posicao: x=").append(pos.getX())
                .append(", y=").append(pos.getY())
                .append(", z=").append(pos.getZ())
                .append(" | Dimensao: ").append(dimension)
                .append(" | Bioma: ").append(biome).append("\n");
        sb.append("- Status: Vida=").append(String.format(Locale.US, "%.1f/%.1f", player.getHealth(), player.getMaxHealth()))
                .append(", Fome=").append(player.getFoodData().getFoodLevel()).append("/20")
                .append(", Nivel XP=").append(player.experienceLevel).append("\n");
        sb.append("- Mundo: Dia ").append(day).append(" (").append(period).append(", tick ").append(timeOfDay)
                .append("), Clima: ").append(weather).append("\n");
        sb.append("- Mao principal: ").append(describeItemStack(player.getMainHandItem())).append("\n");
        if (!player.getOffhandItem().isEmpty()) {
            sb.append("- Mao secundaria: ").append(describeItemStack(player.getOffhandItem())).append("\n");
        }

        if (server != null) {
            List<ServerPlayer> players = server.getPlayerList().getPlayers();
            sb.append("- Jogadores online (").append(players.size()).append("/").append(server.getMaxPlayers()).append("): ");
            int limit = Math.min(players.size(), 15);
            for (int i = 0; i < limit; i++) {
                if (i > 0) sb.append(", ");
                sb.append(players.get(i).getGameProfile().getName());
            }
            if (players.size() > limit) {
                sb.append(" (+").append(players.size() - limit).append(")");
            }
            sb.append("\n");
        }

        return sb.toString();
    }

    public static JsonObject collectOnlinePlayersJson(MinecraftServer server, int opPermissionLevel) {
        JsonObject root = new JsonObject();
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        root.addProperty("onlineCount", players.size());
        root.addProperty("maxPlayers", server.getMaxPlayers());

        JsonArray array = new JsonArray();
        for (ServerPlayer p : players) {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", p.getGameProfile().getName());
            entry.addProperty("dimension", p.serverLevel().dimension().location().toString());
            entry.addProperty("gamemode", p.gameMode.getGameModeForPlayer().getName());
            entry.addProperty("pingMs", p.latency);
            entry.addProperty("isOp", p.hasPermissions(opPermissionLevel));
            array.add(entry);
        }
        root.add("players", array);
        return root;
    }

    public static JsonObject collectServerStatusJson(MinecraftServer server) {
        JsonObject root = new JsonObject();
        float avgTickMs = server.getAverageTickTime();
        double tps = avgTickMs <= 0.0f ? 20.0 : Math.min(20.0, 1000.0 / avgTickMs);

        root.addProperty("minecraftVersion", server.getServerVersion());
        root.addProperty("onlinePlayers", server.getPlayerCount());
        root.addProperty("maxPlayers", server.getMaxPlayers());
        root.addProperty("loadedModCount", ModList.get().size());
        root.addProperty("averageTickMs", Math.round(avgTickMs * 100.0) / 100.0);
        root.addProperty("estimatedTps", Math.round(tps * 100.0) / 100.0);

        ServerLevel overworld = server.overworld();
        long dayTime = overworld.getDayTime();
        root.addProperty("overworldDay", dayTime / 24000L);
        root.addProperty("overworldTimeOfDay", dayTime % 24000L);
        root.addProperty("overworldPeriod", describePeriod(dayTime % 24000L));
        root.addProperty("weather", overworld.isThundering() ? "tempestade" : (overworld.isRaining() ? "chuva" : "limpo"));
        return root;
    }

    public static JsonObject collectPlayerDetailsJson(ServerPlayer player, int opPermissionLevel) {
        JsonObject root = new JsonObject();
        ServerLevel level = player.serverLevel();
        BlockPos pos = player.blockPosition();

        root.addProperty("name", player.getGameProfile().getName());
        root.addProperty("isOp", player.hasPermissions(opPermissionLevel));
        root.addProperty("gamemode", player.gameMode.getGameModeForPlayer().getName());
        root.addProperty("dimension", level.dimension().location().toString());
        root.addProperty("biome", level.getBiome(pos).unwrapKey()
                .map(k -> k.location().toString()).orElse("desconhecido"));

        JsonObject coords = new JsonObject();
        coords.addProperty("x", pos.getX());
        coords.addProperty("y", pos.getY());
        coords.addProperty("z", pos.getZ());
        root.add("position", coords);

        root.addProperty("health", Math.round(player.getHealth() * 10.0) / 10.0);
        root.addProperty("maxHealth", Math.round(player.getMaxHealth() * 10.0) / 10.0);
        root.addProperty("foodLevel", player.getFoodData().getFoodLevel());
        root.addProperty("experienceLevel", player.experienceLevel);
        root.addProperty("mainHand", describeItemStack(player.getMainHandItem()));
        root.addProperty("offHand", describeItemStack(player.getOffhandItem()));

        JsonArray armor = new JsonArray();
        for (ItemStack armorStack : player.getArmorSlots()) {
            if (!armorStack.isEmpty()) {
                armor.add(describeItemStack(armorStack));
            }
        }
        root.add("armor", armor);

        // Summarize inventory grouped by item description/ID to keep payload concise
        Map<String, Integer> inventorySummary = new LinkedHashMap<>();
        for (ItemStack stack : player.getInventory().items) {
            if (stack.isEmpty()) continue;
            String key = describeItemIdAndName(stack);
            inventorySummary.merge(key, stack.getCount(), Integer::sum);
        }
        JsonArray invArray = new JsonArray();
        int added = 0;
        for (Map.Entry<String, Integer> entry : inventorySummary.entrySet()) {
            if (added++ >= 36) break;
            invArray.add(entry.getKey() + " x" + entry.getValue());
        }
        root.add("inventorySummary", invArray);

        JsonArray effects = new JsonArray();
        for (MobEffectInstance effect : player.getActiveEffects()) {
            ResourceLocation effectId = ForgeRegistries.MOB_EFFECTS.getKey(effect.getEffect());
            String id = effectId != null ? effectId.toString() : effect.getDescriptionId();
            effects.add(id + " (lvl " + (effect.getAmplifier() + 1) + ", " + (effect.getDuration() / 20) + "s)");
        }
        root.add("activeEffects", effects);

        return root;
    }

    public static JsonObject searchInstalledModsJson(String query) {
        JsonObject root = new JsonObject();
        String normalized = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<IModInfo> allMods = ModList.get().getMods();
        root.addProperty("totalInstalledMods", allMods.size());
        root.addProperty("query", query == null ? "" : query);

        JsonArray matches = new JsonArray();
        int maxResults = 25;
        for (IModInfo mod : allMods) {
            String modId = mod.getModId();
            String displayName = mod.getDisplayName();
            String description = mod.getDescription() != null ? mod.getDescription() : "";

            boolean isMatch = normalized.isEmpty()
                    || modId.toLowerCase(Locale.ROOT).contains(normalized)
                    || displayName.toLowerCase(Locale.ROOT).contains(normalized)
                    || description.toLowerCase(Locale.ROOT).contains(normalized);

            if (isMatch) {
                JsonObject m = new JsonObject();
                m.addProperty("modId", modId);
                m.addProperty("name", displayName);
                m.addProperty("version", mod.getVersion().toString());
                matches.add(m);
                if (matches.size() >= maxResults) {
                    break;
                }
            }
        }
        root.add("matches", matches);
        return root;
    }

    public static String describeItemStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "vazio";
        }

        StringBuilder sb = new StringBuilder();
        sb.append(describeItemIdAndName(stack));
        if (stack.getCount() > 1) {
            sb.append(" x").append(stack.getCount());
        }
        if (stack.isDamageableItem() && stack.getDamageValue() > 0) {
            int remaining = stack.getMaxDamage() - stack.getDamageValue();
            sb.append(" [durabilidade ").append(remaining).append("/").append(stack.getMaxDamage()).append("]");
        }

        CompoundTag tag = stack.getTag();
        if (tag != null) {
            // Useful for Cursed Walking firearms (TACZ / modded guns & ammo)
            if (tag.contains("GunId")) {
                sb.append(" [GunId=").append(tag.getString("GunId")).append("]");
            }
            if (tag.contains("GunCurrentAmmoCount")) {
                sb.append(" [Municao=").append(tag.getInt("GunCurrentAmmoCount")).append("]");
            }
            if (tag.contains("AmmoId")) {
                sb.append(" [AmmoId=").append(tag.getString("AmmoId")).append("]");
            }
        }
        return sb.toString();
    }

    private static String describeItemIdAndName(ItemStack stack) {
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        String id = key != null ? key.toString() : "unknown";
        String displayName = stack.getHoverName().getString();
        return displayName + " (" + id + ")";
    }

    private static String describePeriod(long timeOfDay) {
        if (timeOfDay < 1000) return "amanhecer";
        if (timeOfDay < 6000) return "manha";
        if (timeOfDay < 12000) return "tarde";
        if (timeOfDay < 13000) return "anoitecer";
        if (timeOfDay < 22500) return "noite";
        return "madrugada";
    }
}

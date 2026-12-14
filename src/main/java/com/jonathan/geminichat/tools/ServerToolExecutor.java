package com.jonathan.geminichat.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.jonathan.geminichat.bridge.DiscordActionBridge;
import com.jonathan.geminichat.config.GeminiConfig;
import com.jonathan.geminichat.context.GameContextCollector;
import com.jonathan.geminichat.gemini.GeminiClient;
import com.jonathan.geminichat.vision.RaycastVision;
import com.jonathan.geminichat.vision.ScreenCaptureManager;
import com.mojang.authlib.GameProfile;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.ServerOpListEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Exposes live Forge 1.20.1 server, vision, Discord music, and OP tools to Gemini via Function Calling.
 * Supports both in-game players and Discord users (linked online, linked offline OP, or unlinked).
 */
public final class ServerToolExecutor {
    private static final Logger LOGGER = LoggerFactory.getLogger(ServerToolExecutor.class);

    private final MinecraftServer server;
    private final UUID requesterUuid; // nullable if unlinked Discord user
    private final String requesterName;
    private final String requesterDiscordId; // nullable if unlinked Minecraft player
    private final boolean requesterIsOp;
    private final boolean enableOpTools;
    private final int opPermissionLevel;
    private final boolean enableRaycastVision;
    private final boolean enableScreenCapture;
    private final ScreenCaptureManager screenCaptureManager;
    private final DiscordActionBridge actionBridge;

    public ServerToolExecutor(
            MinecraftServer server,
            UUID requesterUuid,
            String requesterName,
            String requesterDiscordId,
            boolean requesterIsOp,
            boolean enableOpTools,
            int opPermissionLevel,
            boolean enableRaycastVision,
            boolean enableScreenCapture,
            ScreenCaptureManager screenCaptureManager,
            DiscordActionBridge actionBridge
    ) {
        this.server = server;
        this.requesterUuid = requesterUuid;
        this.requesterName = requesterName;
        this.requesterDiscordId = requesterDiscordId;
        this.requesterIsOp = requesterIsOp;
        this.enableOpTools = enableOpTools;
        this.opPermissionLevel = opPermissionLevel;
        this.enableRaycastVision = enableRaycastVision;
        this.enableScreenCapture = enableScreenCapture;
        this.screenCaptureManager = screenCaptureManager;
        this.actionBridge = actionBridge;
    }

    /**
     * Builds the full Gemini {@code tools} JSON array according to the requester's link & OP status.
     */
    public JsonArray buildToolsSchema() {
        return buildToolsSchema(null);
    }

    /**
     * Builds a minimal Gemini {@code tools} JSON array containing ONLY the tools relevant
     * to the user's request (or {@code null} when no tools are needed).
     */
    public JsonArray buildToolsSchema(GameQueryDetector.Detection filter) {
        if (filter != null && !filter.needsAnyTool()) {
            return null;
        }

        boolean includeGameInfo = filter == null || filter.needsGameInfo();
        boolean includeVision = filter == null || filter.needsVision();
        boolean includeScreen = filter == null || filter.needsScreenCapture();
        boolean includeOp = filter == null || filter.needsOpAction();
        boolean includeMusic = filter == null || filter.needsDiscordMusic();

        JsonArray declarations = new JsonArray();

        if (includeMusic && actionBridge != null) {
            JsonObject musicProps = new JsonObject();
            musicProps.add("action", stringProperty(
                    "Acao de musica no Discord: 'play' (buscar e tocar musica/link), 'pause', 'resume', 'skip', 'stop', 'volume', ou 'queue'."));
            musicProps.add("query", stringProperty(
                    "Nome da musica, artista ou link do YouTube/SoundCloud (obrigatorio quando action='play')."));
            musicProps.add("volume", integerProperty(
                    "Nivel de volume de 0 a 150 (usado quando action='volume')."));
            declarations.add(declareFunction(
                    "control_discord_music",
                    "Controla a musica online na call do Discord (tocar, pausar, retomar, pular, parar, ajustar volume ou ver a fila). Funciona diretamente do chat do Minecraft ou do Discord.",
                    objectSchema(musicProps, "action")
            ));
        }

        if (includeGameInfo) {
            declarations.add(declareFunction(
                    "get_online_players",
                    "Lista todos os jogadores online no servidor com dimensao, gamemode, ping e status de OP.",
                    emptyObjectSchema()
            ));

            declarations.add(declareFunction(
                    "get_server_status",
                    "Retorna o status atual do servidor: TPS estimado, MSPT, versao do Minecraft, quantidade de mods carregados, dia, horario e clima.",
                    emptyObjectSchema()
            ));

            JsonObject searchModsProps = new JsonObject();
            searchModsProps.add("query", stringProperty("Termo para buscar pelo ID, nome ou descricao do mod (ex: 'tacz', 'zombie', 'backpack'). Deixe vazio para listar os primeiros mods."));
            declarations.add(declareFunction(
                    "search_installed_mods",
                    "Busca mods instalados no servidor Forge (util para confirmar quais mods do modpack Cursed Walking estao presentes e suas versoes).",
                    objectSchema(searchModsProps)
            ));
        }

        if (requesterUuid != null) {
            if (includeGameInfo) {
                declarations.add(declareFunction(
                        "get_player_details",
                        "Consulta detalhes completos do jogador que fez a pergunta: posicao, bioma, dimensao, vida, fome, XP, itens nas maos, armadura, resumo do inventario e efeitos ativos.",
                        emptyObjectSchema()
                ));
            }

            if (includeVision && enableRaycastVision) {
                declarations.add(declareFunction(
                        "look_at_target",
                        "Visao 3D no servidor (funciona para todos os jogadores): descobre exatamente qual bloco, mob, zumbi ou jogador esta na mira do jogador, suas propriedades/vida/distancia e lista entidades proximas ao redor.",
                        emptyObjectSchema()
                ));
            }

            if (includeScreen && enableScreenCapture && screenCaptureManager != null) {
                JsonObject capProps = new JsonObject();
                capProps.add("reason", stringProperty("Motivo curto para capturar a tela do Minecraft do jogador (ex: 'ver menu aberto', 'ver construcao')."));
                declarations.add(declareFunction(
                        "capture_player_screen",
                        "Solicita uma captura real da janela do Minecraft do jogador (requer que o jogador tenha o mod opcional instalado no cliente e visao ativada). Use quando precisar enxergar menus, JEI, HUD, inventario visual, bancadas de mods ou construcoes.",
                        objectSchema(capProps)
                ));
            }
        }

        if (includeOp && enableOpTools && requesterIsOp) {
            JsonObject inspectProps = new JsonObject();
            inspectProps.add("player_name", stringProperty("Nome exato do jogador online a inspecionar."));
            declarations.add(declareFunction(
                    "inspect_other_player",
                    "[APENAS OP] Inspeciona posicao, vida, itens na mao, inventario e efeitos de outro jogador online.",
                    objectSchema(inspectProps, "player_name")
            ));

            JsonObject cmdProps = new JsonObject();
            cmdProps.add("command", stringProperty("Comando do Minecraft sem a barra inicial (ex: 'time set day', 'weather clear', 'tp Jogador 0 80 0')."));
            declarations.add(declareFunction(
                    "run_server_command",
                    "[APENAS OP] Executa um comando no servidor Minecraft com as permissoes do jogador OP que fez o pedido e retorna a saida do comando. So use quando o OP pedir explicitamente uma acao.",
                    objectSchema(cmdProps, "command")
            ));
        }

        if (declarations.isEmpty()) {
            return null;
        }

        JsonObject toolWrapper = new JsonObject();
        toolWrapper.add("functionDeclarations", declarations);

        JsonArray toolsArray = new JsonArray();
        toolsArray.add(toolWrapper);
        return toolsArray;
    }

    /**
     * Executes a Gemini function call and returns a structured {@link GeminiClient.ToolResult}
     * (optionally carrying a captured JPEG screenshot for multimodal function responses).
     */
    public GeminiClient.ToolResult execute(String functionName, JsonObject args) {
        JsonObject safeArgs = args != null ? args : new JsonObject();
        try {
            return switch (functionName) {
                case "get_online_players" -> GeminiClient.ToolResult.json(runOnServerThread(() ->
                        GameContextCollector.collectOnlinePlayersJson(server, opPermissionLevel)));

                case "get_server_status" -> GeminiClient.ToolResult.json(runOnServerThread(() ->
                        GameContextCollector.collectServerStatusJson(server)));

                case "get_player_details" -> GeminiClient.ToolResult.json(runOnServerThread(() -> {
                    if (requesterUuid == null) {
                        return errorJson("Conta do Discord ainda nao vinculada a um jogador do Minecraft (use '/gemini link' no jogo).");
                    }
                    ServerPlayer player = server.getPlayerList().getPlayer(requesterUuid);
                    if (player == null) {
                        return errorJson("O jogador vinculado nao esta online no servidor Minecraft no momento.");
                    }
                    return GameContextCollector.collectPlayerDetailsJson(player, opPermissionLevel);
                }));

                case "look_at_target" -> GeminiClient.ToolResult.json(executeLookAtTarget());

                case "capture_player_screen" -> executeCapturePlayerScreen(safeArgs);

                case "search_installed_mods" -> {
                    String query = safeArgs.has("query") && !safeArgs.get("query").isJsonNull()
                            ? safeArgs.get("query").getAsString()
                            : "";
                    yield GeminiClient.ToolResult.json(GameContextCollector.searchInstalledModsJson(query));
                }

                case "inspect_other_player" -> GeminiClient.ToolResult.json(executeInspectOtherPlayer(safeArgs));

                case "run_server_command" -> GeminiClient.ToolResult.json(executeRunServerCommand(safeArgs));

                case "control_discord_music" -> GeminiClient.ToolResult.json(executeControlDiscordMusic(safeArgs));

                default -> GeminiClient.ToolResult.json(errorJson("Ferramenta desconhecida: " + functionName));
            };
        } catch (Exception e) {
            LOGGER.warn("Erro ao executar ferramenta '{}' para {}", functionName, requesterName, e);
            return GeminiClient.ToolResult.json(errorJson("Erro ao executar ferramenta: " + e.getMessage()));
        }
    }

    private JsonObject executeControlDiscordMusic(JsonObject args) {
        if (actionBridge == null) {
            return errorJson("Ponte de acoes com o Discord indisponivel no servidor.");
        }
        String action = args.has("action") && !args.get("action").isJsonNull()
                ? args.get("action").getAsString().trim().toLowerCase(Locale.ROOT)
                : "play";
        String query = args.has("query") && !args.get("query").isJsonNull()
                ? args.get("query").getAsString().trim()
                : "";

        if ("play".equals(action) && query.isEmpty()) {
            return errorJson("Informe o nome da musica ou link no parametro 'query'.");
        }

        JsonObject payload = new JsonObject();
        payload.addProperty("action", action);
        if (!query.isEmpty()) {
            payload.addProperty("query", query);
        }
        if (args.has("volume") && !args.get("volume").isJsonNull()) {
            try {
                payload.addProperty("volume", args.get("volume").getAsInt());
            } catch (Exception ignored) {
            }
        }
        if (requesterDiscordId != null && !requesterDiscordId.isBlank()) {
            payload.addProperty("discordUserId", requesterDiscordId);
        }
        payload.addProperty("requestedBy", requesterName);

        try {
            DiscordActionBridge.ActionResult result = actionBridge
                    .dispatch("discord_music", payload, 15)
                    .get(16, TimeUnit.SECONDS);
            JsonObject out = new JsonObject();
            out.addProperty("ok", result.ok());
            out.addProperty("message", result.message());
            if (result.data() != null) {
                out.add("details", result.data());
            }
            return out;
        } catch (Exception e) {
            return errorJson("Falha ao controlar musica no Discord: " + e.getMessage());
        }
    }

    private JsonObject executeLookAtTarget() {
        if (!enableRaycastVision) {
            return errorJson("Visao 3D (look_at_target) esta desativada na configuracao do servidor.");
        }
        if (requesterUuid == null) {
            return errorJson("Conta do Discord nao vinculada a um jogador do Minecraft. Use '/gemini link' no Minecraft e '/link <codigo>' no Discord.");
        }
        double maxDist = GeminiConfig.RAYCAST_MAX_DISTANCE.get();
        double nearbyRadius = GeminiConfig.NEARBY_ENTITY_RADIUS.get();
        return runOnServerThread(() -> {
            ServerPlayer player = server.getPlayerList().getPlayer(requesterUuid);
            if (player == null) {
                return errorJson("O jogador nao esta online no servidor Minecraft neste momento.");
            }
            return RaycastVision.inspectPlayerView(player, maxDist, nearbyRadius);
        });
    }

    private GeminiClient.ToolResult executeCapturePlayerScreen(JsonObject args) {
        if (!enableScreenCapture || screenCaptureManager == null) {
            return GeminiClient.ToolResult.json(errorJson("Captura de tela do cliente esta desativada na configuracao do servidor."));
        }
        if (requesterUuid == null) {
            return GeminiClient.ToolResult.json(errorJson(
                    "Conta do Discord nao vinculada a um jogador do Minecraft. Use '/gemini link' no jogo ou envie um print direto no chat do Discord."));
        }

        ServerPlayer onlinePlayer = getOnlinePlayerOnServerThread(requesterUuid);
        if (onlinePlayer == null) {
            return GeminiClient.ToolResult.json(errorJson(
                    "O jogador nao esta online no Minecraft neste momento. Ele pode enviar um print no Discord se quiser."));
        }

        String reason = args.has("reason") && !args.get("reason").isJsonNull()
                ? args.get("reason").getAsString()
                : "Pergunta visual do jogador";

        int maxWidth = GeminiConfig.SCREEN_CAPTURE_MAX_WIDTH.get();
        float jpegQuality = GeminiConfig.SCREEN_CAPTURE_JPEG_QUALITY.get().floatValue();
        int timeoutSeconds = GeminiConfig.SCREEN_CAPTURE_TIMEOUT_SECONDS.get();

        ScreenCaptureManager.CaptureResult capture = screenCaptureManager.requestScreenshot(
                onlinePlayer,
                reason,
                maxWidth,
                jpegQuality,
                timeoutSeconds
        );

        if (!capture.success()) {
            JsonObject err = errorJson(capture.error());
            err.addProperty("captured", false);
            return GeminiClient.ToolResult.json(err);
        }

        String displayName = "minecraft_screen.jpg";
        String base64Jpeg = Base64.getEncoder().encodeToString(capture.jpegBytes());

        JsonObject responseJson = new JsonObject();
        responseJson.addProperty("captured", true);
        responseJson.addProperty("player", onlinePlayer.getGameProfile().getName());
        responseJson.addProperty("width", capture.width());
        responseJson.addProperty("height", capture.height());
        JsonObject ref = new JsonObject();
        ref.addProperty("$ref", displayName);
        responseJson.add("screenshot", ref);

        GeminiClient.MediaAttachment attachment = new GeminiClient.MediaAttachment(
                "image/jpeg",
                base64Jpeg,
                displayName
        );
        return GeminiClient.ToolResult.withMedia(responseJson, attachment);
    }

    private JsonObject executeInspectOtherPlayer(JsonObject args) {
        if (!enableOpTools || !requesterIsOp) {
            return errorJson("Permissao negada: ferramenta exclusiva para jogadores OP.");
        }
        String targetName = args.has("player_name") && !args.get("player_name").isJsonNull()
                ? args.get("player_name").getAsString().trim()
                : "";
        if (targetName.isEmpty()) {
            return errorJson("Parametro 'player_name' obrigatorio.");
        }

        return runOnServerThread(() -> {
            if (!verifyOpPermissionOnServerThread()) {
                return errorJson("Permissao OP nao confirmada.");
            }
            ServerPlayer target = server.getPlayerList().getPlayerByName(targetName);
            if (target == null) {
                return errorJson("Jogador '" + targetName + "' nao esta online.");
            }
            return GameContextCollector.collectPlayerDetailsJson(target, opPermissionLevel);
        });
    }

    private JsonObject executeRunServerCommand(JsonObject args) {
        if (!enableOpTools || !requesterIsOp) {
            return errorJson("Permissao negada: apenas jogadores OP podem executar comandos.");
        }
        String rawCommand = args.has("command") && !args.get("command").isJsonNull()
                ? args.get("command").getAsString()
                : "";

        CommandGuard.ValidationResult validation = CommandGuard.validate(
                rawCommand,
                GeminiConfig.BLOCKED_OP_COMMANDS.get()
        );
        if (!validation.allowed()) {
            LOGGER.warn("[Gemini OP Tool] Comando bloqueado para {}: '{}' ({})",
                    requesterName, rawCommand, validation.reason());
            return errorJson(validation.reason());
        }

        String commandToRun = validation.normalizedCommand();
        return runOnServerThread(() -> {
            if (!verifyOpPermissionOnServerThread()) {
                return errorJson("Permissao OP nao confirmada no servidor.");
            }

            List<String> capturedOutput = new ArrayList<>();
            CommandSource capturingSource = new CommandSource() {
                @Override
                public void sendSystemMessage(Component component) {
                    capturedOutput.add(component.getString());
                }

                @Override
                public boolean acceptsSuccess() {
                    return true;
                }

                @Override
                public boolean acceptsFailure() {
                    return true;
                }

                @Override
                public boolean shouldInformAdmins() {
                    return true;
                }
            };

            ServerPlayer onlineRequester = requesterUuid != null
                    ? server.getPlayerList().getPlayer(requesterUuid)
                    : null;

            CommandSourceStack stack = onlineRequester != null
                    ? onlineRequester.createCommandSourceStack().withSource(capturingSource)
                    : server.createCommandSourceStack()
                            .withPermission(opPermissionLevel)
                            .withSource(capturingSource);

            LOGGER.info("[Gemini OP Tool] {} executou via Gemini: /{}", requesterName, commandToRun);

            server.getCommands().performPrefixedCommand(stack, commandToRun);

            JsonObject result = new JsonObject();
            result.addProperty("executed", true);
            result.addProperty("command", "/" + commandToRun);
            JsonArray lines = new JsonArray();
            for (String line : capturedOutput) {
                lines.add(line);
            }
            result.add("output", lines);
            return result;
        });
    }

    private boolean verifyOpPermissionOnServerThread() {
        if (requesterUuid == null) {
            return false;
        }
        ServerPlayer online = server.getPlayerList().getPlayer(requesterUuid);
        if (online != null) {
            return online.hasPermissions(opPermissionLevel);
        }
        return isOfflineOp(server, requesterUuid, requesterName, opPermissionLevel);
    }

    public static boolean isOfflineOp(MinecraftServer server, UUID uuid, String name, int requiredLevel) {
        if (server == null || uuid == null) {
            return false;
        }
        GameProfile profile = new GameProfile(uuid, name != null ? name : uuid.toString());
        ServerOpListEntry entry = server.getPlayerList().getOps().get(profile);
        return entry != null && entry.getLevel() >= requiredLevel;
    }

    private ServerPlayer getOnlinePlayerOnServerThread(UUID uuid) {
        CompletableFuture<ServerPlayer> future = new CompletableFuture<>();
        server.execute(() -> future.complete(server.getPlayerList().getPlayer(uuid)));
        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    private JsonObject runOnServerThread(Supplier<JsonObject> supplier) {
        CompletableFuture<JsonObject> future = new CompletableFuture<>();
        server.execute(() -> {
            try {
                future.complete(supplier.get());
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        });
        try {
            return future.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            return errorJson("Timeout ou erro ao consultar estado do servidor: " + e.getMessage());
        }
    }

    private static JsonObject declareFunction(String name, String description, JsonObject parameters) {
        JsonObject fn = new JsonObject();
        fn.addProperty("name", name);
        fn.addProperty("description", description);
        fn.add("parameters", parameters);
        return fn;
    }

    private static JsonObject emptyObjectSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "OBJECT");
        schema.add("properties", new JsonObject());
        return schema;
    }

    private static JsonObject objectSchema(JsonObject properties, String... requiredFields) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "OBJECT");
        schema.add("properties", properties);
        if (requiredFields != null && requiredFields.length > 0) {
            JsonArray req = new JsonArray();
            for (String field : requiredFields) {
                req.add(field);
            }
            schema.add("required", req);
        }
        return schema;
    }

    private static JsonObject stringProperty(String description) {
        JsonObject prop = new JsonObject();
        prop.addProperty("type", "STRING");
        prop.addProperty("description", description);
        return prop;
    }

    private static JsonObject integerProperty(String description) {
        JsonObject prop = new JsonObject();
        prop.addProperty("type", "INTEGER");
        prop.addProperty("description", description);
        return prop;
    }

    private static JsonObject errorJson(String message) {
        JsonObject obj = new JsonObject();
        obj.addProperty("error", message);
        return obj;
    }
}

package com.jonathan.geminichat.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.jonathan.geminichat.config.GeminiConfig;
import com.jonathan.geminichat.context.GameContextCollector;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Exposes live Forge 1.20.1 server tools to Gemini via Function Calling.
 * Every tool interacting with Minecraft runs safely on the main server thread.
 */
public final class ServerToolExecutor {
    private static final Logger LOGGER = LoggerFactory.getLogger(ServerToolExecutor.class);

    private final MinecraftServer server;
    private final UUID requesterUuid;
    private final String requesterName;
    private final boolean requesterIsOp;
    private final boolean enableOpTools;
    private final int opPermissionLevel;

    public ServerToolExecutor(
            MinecraftServer server,
            UUID requesterUuid,
            String requesterName,
            boolean requesterIsOp,
            boolean enableOpTools,
            int opPermissionLevel
    ) {
        this.server = server;
        this.requesterUuid = requesterUuid;
        this.requesterName = requesterName;
        this.requesterIsOp = requesterIsOp;
        this.enableOpTools = enableOpTools;
        this.opPermissionLevel = opPermissionLevel;
    }

    /**
     * Builds the Gemini {@code tools} JSON array according to the requester's permissions.
     */
    public JsonArray buildToolsSchema() {
        JsonArray declarations = new JsonArray();

        // Read-only tools available to all players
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

        declarations.add(declareFunction(
                "get_player_details",
                "Consulta detalhes completos do jogador que fez a pergunta: posicao, bioma, dimensao, vida, fome, XP, itens nas maos, armadura, resumo do inventario e efeitos ativos.",
                emptyObjectSchema()
        ));

        JsonObject searchModsProps = new JsonObject();
        searchModsProps.add("query", stringProperty("Termo para buscar pelo ID, nome ou descricao do mod (ex: 'tacz', 'zombie', 'backpack'). Deixe vazio para listar os primeiros mods."));
        declarations.add(declareFunction(
                "search_installed_mods",
                "Busca mods instalados no servidor Forge (util para confirmar quais mods do modpack Cursed Walking estao presentes e suas versoes).",
                objectSchema(searchModsProps)
        ));

        // Administrative tools strictly exposed only to OPs when enabled in config
        if (enableOpTools && requesterIsOp) {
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

        JsonObject toolWrapper = new JsonObject();
        toolWrapper.add("functionDeclarations", declarations);

        JsonArray toolsArray = new JsonArray();
        toolsArray.add(toolWrapper);
        return toolsArray;
    }

    /**
     * Executes a Gemini function call and returns a structured JSON object response.
     */
    public JsonObject execute(String functionName, JsonObject args) {
        JsonObject safeArgs = args != null ? args : new JsonObject();
        try {
            return switch (functionName) {
                case "get_online_players" -> runOnServerThread(() ->
                        GameContextCollector.collectOnlinePlayersJson(server, opPermissionLevel));

                case "get_server_status" -> runOnServerThread(() ->
                        GameContextCollector.collectServerStatusJson(server));

                case "get_player_details" -> runOnServerThread(() -> {
                    ServerPlayer player = server.getPlayerList().getPlayer(requesterUuid);
                    if (player == null) {
                        return errorJson("Jogador nao esta mais online.");
                    }
                    return GameContextCollector.collectPlayerDetailsJson(player, opPermissionLevel);
                });

                case "search_installed_mods" -> {
                    String query = safeArgs.has("query") && !safeArgs.get("query").isJsonNull()
                            ? safeArgs.get("query").getAsString()
                            : "";
                    yield GameContextCollector.searchInstalledModsJson(query);
                }

                case "inspect_other_player" -> executeInspectOtherPlayer(safeArgs);

                case "run_server_command" -> executeRunServerCommand(safeArgs);

                default -> errorJson("Ferramenta desconhecida: " + functionName);
            };
        } catch (Exception e) {
            LOGGER.warn("Erro ao executar ferramenta '{}' para {}", functionName, requesterName, e);
            return errorJson("Erro ao executar ferramenta: " + e.getMessage());
        }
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
            ServerPlayer requester = server.getPlayerList().getPlayer(requesterUuid);
            if (requester == null || !requester.hasPermissions(opPermissionLevel)) {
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
            ServerPlayer requester = server.getPlayerList().getPlayer(requesterUuid);
            if (requester == null || !requester.hasPermissions(opPermissionLevel)) {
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

            CommandSourceStack stack = requester.createCommandSourceStack().withSource(capturingSource);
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

    private static JsonObject errorJson(String message) {
        JsonObject obj = new JsonObject();
        obj.addProperty("error", message);
        return obj;
    }
}

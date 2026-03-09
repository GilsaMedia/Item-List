package com.itemgoal;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

public class ItemGoalClient implements ClientModInitializer {

    private static final List<GoalEntry> GOALS = new ArrayList<>();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String GOALS_FILE = "config/itemgoal_goals.json";

    private record GoalEntry(Identifier itemId, int goalAmount) {}

    private static final SuggestionProvider<FabricClientCommandSource> ITEM_SUGGESTIONS = (_context, builder) -> {
        String remaining = builder.getRemainingLowerCase();
        for (Identifier id : Registries.ITEM.getIds()) {
            String idStr = id.toString();
            boolean matches = remaining.isEmpty()
                || idStr.startsWith(remaining)
                || id.getPath().startsWith(remaining);
            if (matches) {
                Item item = Registries.ITEM.get(id);
                Text tooltip = item.getDefaultStack().getName();
                builder.suggest(idStr, tooltip);
            }
        }
        return builder.buildFuture();
    };

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(
                ClientCommandManager.literal("itemgoal")
                    .then(ClientCommandManager.literal("set")
                        .then(ClientCommandManager.argument("amount", IntegerArgumentType.integer(1))
                            .then(ClientCommandManager.argument("item", StringArgumentType.greedyString())
                                .suggests(ITEM_SUGGESTIONS)
                                .executes(context -> {
                                    int amount = IntegerArgumentType.getInteger(context, "amount");
                                    String itemArg = StringArgumentType.getString(context, "item").trim();
                                    return executeSet(context.getSource(), itemArg, amount);
                                }))))
                    .then(ClientCommandManager.literal("remove")
                        .then(ClientCommandManager.argument("item", StringArgumentType.greedyString())
                            .suggests(ITEM_SUGGESTIONS)
                            .executes(context -> executeRemove(context.getSource(), StringArgumentType.getString(context, "item").trim()))))
                    .then(ClientCommandManager.literal("clear")
                        .executes(context -> executeClear(context.getSource())))
                    .then(ClientCommandManager.literal("help")
                        .executes(context -> executeHelp(context.getSource())))
            );
        });

        HudElementRegistry.addLast(
            Identifier.of("itemgoal", "goal_tracker"),
            this::renderGoalHud);

        loadGoals();
    }

    private static Path getGoalsPath() {
        var runDir = MinecraftClient.getInstance().runDirectory;
        return runDir != null ? runDir.toPath().resolve(GOALS_FILE) : null;
    }

    private static void loadGoals() {
        GOALS.clear();
        try {
            Path path = getGoalsPath();
            if (path == null) return;
            if (!Files.exists(path)) return;
            try (BufferedReader reader = Files.newBufferedReader(path)) {
                JsonArray arr = GSON.fromJson(reader, JsonArray.class);
                if (arr == null) return;
                for (JsonElement el : arr) {
                    JsonObject ob = el.getAsJsonObject();
                    String item = ob.get("item").getAsString();
                    int amount = ob.get("amount").getAsInt();
                    GOALS.add(new GoalEntry(parseItemId(item), amount));
                }
            }
        } catch (Exception ignored) {
            // Invalid file or missing – keep empty list
        }
    }

    private static void saveGoals() {
        try {
            Path path = getGoalsPath();
            if (path == null) return;
            Files.createDirectories(path.getParent());
            try (BufferedWriter writer = Files.newBufferedWriter(path)) {
                JsonArray arr = new JsonArray();
                for (GoalEntry g : GOALS) {
                    JsonObject ob = new JsonObject();
                    ob.addProperty("item", g.itemId.toString());
                    ob.addProperty("amount", g.goalAmount);
                    arr.add(ob);
                }
                GSON.toJson(arr, writer);
            }
        } catch (Exception ignored) {
            // Ignore save errors
        }
    }

    private static int executeSet(FabricClientCommandSource source, String itemArg, int amount) {
        Identifier itemId = parseItemId(itemArg);
        if (!Registries.ITEM.containsId(itemId)) {
            source.sendError(Text.literal("Unknown item: " + itemId));
            return 0;
        }
        // Update existing goal or add new one
        for (int i = 0; i < GOALS.size(); i++) {
            if (GOALS.get(i).itemId.equals(itemId)) {
                GOALS.set(i, new GoalEntry(itemId, amount));
                saveGoals();
                source.sendFeedback(Text.literal("Goal updated: " + formatItemName(itemId.getPath()) + " x" + amount));
                return 1;
            }
        }
        GOALS.add(new GoalEntry(itemId, amount));
        saveGoals();
        String displayName = formatItemName(itemId.getPath());
        source.sendFeedback(Text.literal("Goal added: " + displayName + " x" + amount));
        return 1;
    }

    private static int executeRemove(FabricClientCommandSource source, String itemArg) {
        Identifier itemId = parseItemId(itemArg);
        for (Iterator<GoalEntry> it = GOALS.iterator(); it.hasNext(); ) {
            if (it.next().itemId.equals(itemId)) {
                it.remove();
                saveGoals();
                source.sendFeedback(Text.literal("Removed goal: " + formatItemName(itemId.getPath())));
                return 1;
            }
        }
        source.sendError(Text.literal("No goal found for: " + itemId));
        return 0;
    }

    private static int executeClear(FabricClientCommandSource source) {
        GOALS.clear();
        saveGoals();
        source.sendFeedback(Text.literal("All item goals cleared."));
        return 1;
    }

    private static int executeHelp(FabricClientCommandSource source) {
        source.sendFeedback(Text.literal("--- Item Goal Tracker ---"));
        source.sendFeedback(Text.literal("/itemgoal set <amount> <item> - Add/update a goal"));
        source.sendFeedback(Text.literal("/itemgoal remove <item> - Remove a goal"));
        source.sendFeedback(Text.literal("/itemgoal clear - Clear all goals"));
        source.sendFeedback(Text.literal("/itemgoal help - Show this help"));
        source.sendFeedback(Text.literal("Example: /itemgoal set 1476 iron_ingot"));
        return 1;
    }

    private static Identifier parseItemId(String itemArg) {
        if (itemArg.contains(":")) {
            String[] parts = itemArg.split(":", 2);
            return Identifier.of(parts[0], parts[1]);
        }
        return Identifier.of("minecraft", itemArg);
    }

    private static String formatItemName(String itemId) {
        String[] words = itemId.split("_");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            if (i > 0) sb.append(" ");
            if (!words[i].isEmpty()) {
                sb.append(Character.toUpperCase(words[i].charAt(0)));
                if (words[i].length() > 1) {
                    sb.append(words[i].substring(1).toLowerCase());
                }
            }
        }
        return sb.toString();
    }

    private void renderGoalHud(net.minecraft.client.gui.DrawContext drawContext, RenderTickCounter tickCounter) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (GOALS.isEmpty() || client.player == null || client.options.hudHidden) {
            return;
        }

        // Remove completed goals and notify
        GOALS.removeIf(goal -> {
            if (countItems(client, goal.itemId) >= goal.goalAmount) {
                String name = formatItemName(goal.itemId.getPath());
                client.player.sendMessage(Text.literal("\u2713 Goal complete! " + goal.goalAmount + " " + name), true);
                return true;
            }
            return false;
        });
        saveGoals();
        if (GOALS.isEmpty()) {
            return;
        }

        int screenWidth = drawContext.getScaledWindowWidth();
        int iconSize = 16;
        int padding = 2;
        int numbersLeft = 35; // leftmost digit always 35px from panel left
        int textSpace = 90; // room for "99999/99999"
        int rowHeight = 18;
        int panelWidth = numbersLeft + textSpace + padding * 2;
        int x = screenWidth - panelWidth - 10;
        int y = 10;

        var textRenderer = client.textRenderer;
        int textColor = 0xFFFFFF;
        int panelHeight = GOALS.size() * rowHeight + padding * 2;

        // Dark background
        drawContext.fill(x, y, x + panelWidth, y + panelHeight, 0xAA000000);

        for (int i = 0; i < GOALS.size(); i++) {
            GoalEntry goal = GOALS.get(i);
            int rowY = y + padding + i * rowHeight;

            Item goalItem = Registries.ITEM.get(goal.itemId);
            int currentCount = countItems(client, goal.itemId);

            // Icon on left; overlay at text position (drawText doesn't render in HUD)
            int iconX = x + padding;
            int displayCount = currentCount == 0 ? 1 : Math.min(currentCount, 99);
            ItemStack stack = new ItemStack(goalItem, displayCount);
            drawContext.drawItemWithoutEntity(stack, iconX, rowY);
            String numbers = currentCount + "/" + goal.goalAmount;
            // Overlay is right-aligned in 16x16 slot; adjust so leftmost digit is at numbersLeft
            int textWidth = textRenderer.getWidth(numbers);
            int textX = x + numbersLeft + textWidth - 16; // slot x where right edge = numbersLeft+textWidth
            drawContext.drawStackOverlay(textRenderer, stack, textX, rowY, numbers);
        }

        // Border
        drawContext.drawStrokedRectangle(x, y, panelWidth, panelHeight, 0xFF888888);
    }

    private int countItems(MinecraftClient client, Identifier itemId) {
        int count = 0;
        Item goalItem = Registries.ITEM.get(itemId);
        var inv = client.player.getInventory();

        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.getItem() == goalItem) {
                count += stack.getCount();
            }
        }
        ItemStack offhand = inv.getStack(40);
        if (offhand.getItem() == goalItem) {
            count += offhand.getCount();
        }
        return count;
    }
}

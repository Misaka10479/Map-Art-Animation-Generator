// SPDX-License-Identifier: LGPL-3.0-only
package com.mystikus.mapanimation;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.server.MinecraftServer;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MapAnimationClient implements ClientModInitializer {
    public static final String MOD_ID = "map_frame_runner";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    private static final WorldSettingsStore SETTINGS_STORE = new WorldSettingsStore();
    private static MinecraftServer configuredServer;

    @Override
    public void onInitializeClient() {
        if (!FabricLoader.getInstance().isModLoaded("litematica")
                || !FabricLoader.getInstance().isModLoaded("malilib")) {
            LOGGER.error("Litematica and MaLiLib are required.");
            return;
        }
        MapAnimationKeybinds.register();
        LOGGER.info("Map Art Animation Generator loaded. Press U in a singleplayer world to open settings.");
    }

    public static void openSettingsScreen() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null || client.getServer() == null || !client.isInSingleplayer()) {
            notifyPlayer("只能在单人世界中打开地图画动画生成器。");
            return;
        }
        try {
            WorldSettings settings = SETTINGS_STORE.load(client);
            client.setScreen(new MapAnimationSettingsScreen(client.currentScreen, settings));
        } catch (Exception e) {
            notifyPlayer("无法打开设置：" + safeMessage(e));
        }
    }

    /** Applies the active world's saved opening key only when the joined server changes. */
    public static void tickClient(MinecraftClient client) {
        try {
            MinecraftServer server = client.getServer();
            if (server == configuredServer) {
                return;
            }
            configuredServer = server;
            // Any scheduler task belongs to the previous integrated-server instance.
            // It cannot survive a confirmed server/world change.
            AutomationController.onClientServerChanged(server);
            if (server == null || !client.isInSingleplayer()) {
                SETTINGS_STORE.forgetCurrentWorld();
                MapAnimationKeybinds.applySerializedValue("U");
                return;
            }
            try {
                WorldSettings settings = SETTINGS_STORE.load(client);
                MapAnimationKeybinds.applySerializedValue(settings.openSettingsKey);
            } catch (Exception e) {
                LOGGER.warn("Could not load map-animation settings for the active world", e);
            }
        } finally {
            // This is the tail of MinecraftClient.tick, not MaLiLib's key-event
            // iterator.  It is therefore safe to rebuild MaLiLib's used-key map.
            MapAnimationKeybinds.flushPendingKeybindUpdate();
        }
    }

    public static WorldSettings loadWorldSettings(MinecraftClient client) throws Exception {
        WorldSettings settings = SETTINGS_STORE.load(client);
        MapAnimationKeybinds.applySerializedValue(settings.openSettingsKey);
        return settings;
    }

    public static void saveWorldSettings(MinecraftClient client, WorldSettings settings) throws Exception {
        settings.openSettingsKey = MapAnimationKeybinds.serializedValue();
        SETTINGS_STORE.save(client, settings);
    }

    public static void notifyPlayer(String message) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player != null) {
            client.player.sendMessage(Text.literal("[地图画动画生成器] " + message), false);
        } else {
            LOGGER.info(message);
        }
    }

    private static String safeMessage(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }
}

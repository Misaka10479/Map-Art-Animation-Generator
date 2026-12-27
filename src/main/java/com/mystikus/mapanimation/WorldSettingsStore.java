// SPDX-License-Identifier: LGPL-3.0-only
package com.mystikus.mapanimation;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.MinecraftClient;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Persists one settings file alongside the active singleplayer save. */
public final class WorldSettingsStore {
    private static final String FILE_NAME = "map-frame-runner.json";

    private Path loadedPath;
    private WorldSettings loadedSettings;

    public synchronized WorldSettings load(MinecraftClient client) throws IOException {
        Path path = pathFor(client);
        if (path.equals(loadedPath) && loadedSettings != null) {
            return loadedSettings;
        }
        WorldSettings settings = WorldSettings.defaults();
        if (Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
                settings = WorldSettings.fromJson(root);
            } catch (RuntimeException e) {
                throw new IOException("无法读取世界设置：" + path.getFileName() + "（" + e.getMessage() + "）", e);
            }
        }
        loadedPath = path;
        loadedSettings = settings;
        return settings;
    }

    public synchronized void save(MinecraftClient client, WorldSettings settings) throws IOException {
        Path path = pathFor(client);
        settings.normalize();
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), "map-frame-runner-", ".tmp");
        try {
            Files.writeString(temporary, settings.toJson().toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        loadedPath = path;
        loadedSettings = settings;
    }

    public synchronized void forgetCurrentWorld() {
        loadedPath = null;
        loadedSettings = null;
    }

    private static Path pathFor(MinecraftClient client) throws IOException {
        if (client == null || !client.isInSingleplayer() || client.getServer() == null) {
            throw new IOException("只能在单人世界中读取地图画动画生成器。");
        }
        MinecraftServer server = client.getServer();
        Path root = server.getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
        return root.resolve("data").resolve(FILE_NAME).normalize();
    }
}

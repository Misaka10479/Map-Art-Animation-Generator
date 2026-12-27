// SPDX-License-Identifier: LGPL-3.0-only
package com.mystikus.mapanimation;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Immutable snapshot of the active world's settings for one automation run. */
public final class RunConfiguration {

    public final Path instanceRoot;
    public final Path schematicDirectory;
    public final Path screenshotDirectory;
    public final FrameCatalog frameCatalog;
    public final int placementX;
    public final int placementY;
    public final int placementZ;
    public final int clearMinX;
    public final int clearMinY;
    public final int clearMinZ;
    public final int clearMaxX;
    public final int clearMaxY;
    public final int clearMaxZ;
    /**
     * Player-configured location used only to load the chunks around a pending
     * Litematica paste.  It intentionally does not depend on any Litematica
     * placement display/bounds cache.
     */
    public final PasteLoadCenter pasteLoadCenter;
    public final Camera camera;
    public final int stickSourceSlot;
    public final List<MapRefresh> mapRefreshes;

    private RunConfiguration(
            Path instanceRoot,
            Path schematicDirectory,
            Path screenshotDirectory,
            FrameCatalog frameCatalog,
            int placementX,
            int placementY,
            int placementZ,
            int clearMinX,
            int clearMinY,
            int clearMinZ,
            int clearMaxX,
            int clearMaxY,
            int clearMaxZ,
            PasteLoadCenter pasteLoadCenter,
            Camera camera,
            int stickSourceSlot,
            List<MapRefresh> mapRefreshes) {
        this.instanceRoot = instanceRoot;
        this.schematicDirectory = schematicDirectory;
        this.screenshotDirectory = screenshotDirectory;
        this.frameCatalog = frameCatalog;
        this.placementX = placementX;
        this.placementY = placementY;
        this.placementZ = placementZ;
        this.clearMinX = clearMinX;
        this.clearMinY = clearMinY;
        this.clearMinZ = clearMinZ;
        this.clearMaxX = clearMaxX;
        this.clearMaxY = clearMaxY;
        this.clearMaxZ = clearMaxZ;
        this.pasteLoadCenter = pasteLoadCenter;
        this.camera = camera;
        this.stickSourceSlot = stickSourceSlot;
        this.mapRefreshes = List.copyOf(mapRefreshes);
    }

    public static RunConfiguration fromSettings(MinecraftClient client, WorldSettings settings) throws IOException {
        settings.normalize();
        Path instanceRoot = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        Path schematicDirectory = instanceRoot.resolve("schematics").normalize();
        Path screenshotDirectory = instanceRoot.resolve("screenshots").normalize();
        Files.createDirectories(screenshotDirectory);

        FrameCatalog frameCatalog = FrameCatalog.scan(schematicDirectory);
        WorldSettings.BlockCoordinate first = settings.clearFirst;
        WorldSettings.BlockCoordinate second = settings.clearSecond;
        WorldSettings.Coordinate configuredLoadCenter = settings.pasteLoadCenter;
        if (configuredLoadCenter == null) {
            throw new IllegalArgumentException("请在“坐标选项”中填写蓝图加载中心的 X、Y、Z 坐标。");
        }
        if (!Double.isFinite(configuredLoadCenter.x) || !Double.isFinite(configuredLoadCenter.y)
                || !Double.isFinite(configuredLoadCenter.z)) {
            throw new IllegalArgumentException("蓝图加载中心的 X、Y、Z 坐标必须是有限数字。");
        }
        PasteLoadCenter pasteLoadCenter = new PasteLoadCenter(
                configuredLoadCenter.x, configuredLoadCenter.y, configuredLoadCenter.z);
        List<MapRefresh> refreshes = new ArrayList<>();
        for (int index = 0; index < settings.mapCount(); index++) {
            WorldSettings.MapSettings map = settings.maps.get(index);
            validateRefreshCoordinates(index, map);
            WorldSettings.SlotPosition source = new WorldSettings.SlotPosition(map.source.row, map.source.column);
            refreshes.add(new MapRefresh(index, map.mapId, source.inventoryIndex(), source.displayName(),
                    map.refreshX, map.refreshY, map.refreshZ));
        }
        // A row runs along X. Therefore Z chooses the row first and X chooses the
        // position inside that row. The original settings index gives coincident
        // refresh points a deterministic, stable order.
        refreshes.sort(Comparator.comparingDouble(MapRefresh::z)
                .thenComparingDouble(MapRefresh::x)
                .thenComparingInt(MapRefresh::index));
        WorldSettings.Camera sourceCamera = settings.camera;
        validateCamera(sourceCamera);
        Camera camera = new Camera(sourceCamera.x, sourceCamera.y, sourceCamera.z, sourceCamera.yaw, sourceCamera.pitch);
        return new RunConfiguration(
                instanceRoot,
                schematicDirectory,
                screenshotDirectory,
                frameCatalog,
                settings.placementOrigin.x,
                settings.placementOrigin.y,
                settings.placementOrigin.z,
                Math.min(first.x, second.x),
                Math.min(first.y, second.y),
                Math.min(first.z, second.z),
                Math.max(first.x, second.x),
                Math.max(first.y, second.y),
                Math.max(first.z, second.z),
                pasteLoadCenter,
                camera,
                settings.stickSource.inventoryIndex(),
                refreshes);
    }

    /**
     * Reserves a non-conflicting final screenshot path for an in-flight writer.
     * The caller must keep the reservation until the temporary screenshot has been
     * copied into this name (or has failed), because the vanilla recorder writes
     * asynchronously.
     */
    public Path reserveNextScreenshotPath(FrameCatalog.FrameRef frame, java.util.Set<Path> reservations) throws IOException {
        if (reservations == null) {
            throw new IllegalArgumentException("截图保留集合不可为空。");
        }
        String stem = frame.stem();
        synchronized (reservations) {
            for (int copy = 0; copy < Integer.MAX_VALUE; copy++) {
                String name = copy == 0 ? stem + ".png" : stem + "（" + copy + "）.png";
                Path candidate = screenshotDirectory.resolve(name).normalize();
                if (!candidate.getParent().equals(screenshotDirectory)) {
                    throw new IOException("截图路径超出 screenshots 文件夹。");
                }
                if (!Files.exists(candidate) && reservations.add(candidate)) {
                    return candidate;
                }
            }
        }
        throw new IOException("无法为截图选择未占用文件名：" + stem);
    }

    private static void validateRefreshCoordinates(int mapIndex, WorldSettings.MapSettings map) {
        if (!Double.isFinite(map.refreshX) || !Double.isFinite(map.refreshY) || !Double.isFinite(map.refreshZ)) {
            throw new IllegalArgumentException("地图 " + (mapIndex + 1) + " 的刷新点必须是有限数字。");
        }
    }

    private static void validateCamera(WorldSettings.Camera camera) {
        if (camera == null || !Double.isFinite(camera.x) || !Double.isFinite(camera.y)
                || !Double.isFinite(camera.z) || !Float.isFinite(camera.yaw) || !Float.isFinite(camera.pitch)) {
            throw new IllegalArgumentException("固定机位坐标、朝向和俯仰必须是有限数字。");
        }
    }

    public record Camera(double x, double y, double z, float yaw, float pitch) {
    }

    /** Exact player-entered location used to keep the target paste chunks loaded. */
    public record PasteLoadCenter(double x, double y, double z) {
    }

    public record MapRefresh(int index, int mapId, int sourceSlot, String sourceDisplayName,
                             double x, double y, double z) {
    }
}

// SPDX-License-Identifier: LGPL-3.0-only
package com.mystikus.mapanimation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Editable, world-local settings for one map-animation stage.
 *
 * <p>Inventory coordinates deliberately mirror the Minecraft inventory UI:
 * rows 1–3 are the main inventory and row 4 is the hotbar. Columns are 1–9.
 * This prevents a configuration from depending on opaque Minecraft slot IDs.</p>
 */
public final class WorldSettings {
    public static final int MAX_EDITABLE_MAPS = 4_096;

    public int mapsX = 2;
    public int mapsZ = 3;
    public BlockCoordinate placementOrigin = new BlockCoordinate(-193, -59, -65);
    /**
     * Optional player-supplied position used only to load chunks around a pasted
     * schematic. No fallback is supplied: older world settings did not contain
     * this value, and guessing a centre could move the player elsewhere.
     */
    public Coordinate pasteLoadCenter;
    public BlockCoordinate clearFirst = new BlockCoordinate(-192, -59, -65);
    public BlockCoordinate clearSecond = new BlockCoordinate(192, 255, 192);
    public Camera camera = new Camera(-1.5, -27.5, -86.5, 0.0F, 0.0F);
    public SlotPosition stickSource = new SlotPosition(4, 7);
    public String openSettingsKey = "U";
    public final List<MapSettings> maps = new ArrayList<>();

    public WorldSettings() {
    }

    public static WorldSettings defaults() {
        // A fresh instance keeps edits isolated between worlds. Existing saves
        // continue through fromJson with their original legacy fallback values.
        WorldSettings settings = new WorldSettings();
        settings.mapsX = 5;
        settings.mapsZ = 3;
        settings.placementOrigin = new BlockCoordinate(-65, -60, -65);
        settings.pasteLoadCenter = new Coordinate(256, 0, 128);
        settings.clearFirst = new BlockCoordinate(575, -61, 319);
        settings.clearSecond = new BlockCoordinate(-64, 319, -65);
        settings.camera = new Camera(256.5, 1, 384.5, -180F, 0F);
        settings.stickSource = new SlotPosition(1, 6);
        for (int id = 0; id < settings.mapCount(); id++) {
            int row = id / settings.mapsX;
            int offset = id % settings.mapsX;
            int col = row % 2 == 0 ? offset : settings.mapsX - 1 - offset;
            settings.maps.add(new MapSettings(id, new SlotPosition(row + 1, col + 1),
                    col * 128, 0, row * 128));
        }
        settings.normalize();
        return settings;
    }

    public int mapCount() {
        if (mapsX < 1 || mapsZ < 1) {
            throw new IllegalArgumentException("地图画尺寸必须为正整数。");
        }
        long count = (long) mapsX * mapsZ;
        if (count > MAX_EDITABLE_MAPS) {
            throw new IllegalArgumentException("地图数量过大（最多 " + MAX_EDITABLE_MAPS + " 张）。");
        }
        return (int) count;
    }

    public void normalize() {
        // Only supply omitted structural objects here. Invalid values must remain
        // visible to the player and be rejected on commit/preflight, rather than being
        // silently clamped to a different slot, dimension, or coordinate.
        if (placementOrigin == null) placementOrigin = new BlockCoordinate(-193, -59, -65);
        if (clearFirst == null) clearFirst = new BlockCoordinate(-192, -59, -65);
        if (clearSecond == null) clearSecond = new BlockCoordinate(192, 255, 192);
        if (camera == null) camera = new Camera(-1.5, -27.5, -86.5, 0.0F, 0.0F);
        if (stickSource == null) stickSource = new SlotPosition(4, 7);
        int count = mapCount();
        while (maps.size() < count) {
            maps.add(new MapSettings());
        }
        // Keep surplus entries when m*n becomes smaller: increasing the size again
        // restores the player's earlier map setup instead of discarding it.
        for (int index = 0; index < maps.size(); index++) {
            MapSettings map = maps.get(index);
            if (map == null) {
                map = new MapSettings();
                maps.set(index, map);
            }
            map.normalize();
        }
        if (openSettingsKey == null || openSettingsKey.isBlank()) {
            openSettingsKey = "U";
        }
    }

    public JsonObject toJson() {
        normalize();
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        root.addProperty("maps_x", mapsX);
        root.addProperty("maps_z", mapsZ);
        root.add("placement_origin", placementOrigin.toJson());
        if (pasteLoadCenter != null) {
            root.add("paste_load_center", pasteLoadCenter.toJson());
        }
        root.add("clear_first", clearFirst.toJson());
        root.add("clear_second", clearSecond.toJson());
        root.add("camera", camera.toJson());
        root.add("stick_source", stickSource.toJson());
        root.addProperty("open_settings_key", openSettingsKey);
        JsonArray mapArray = new JsonArray();
        for (MapSettings map : maps) {
            mapArray.add(map.toJson());
        }
        root.add("maps", mapArray);
        return root;
    }

    public static WorldSettings fromJson(JsonObject root) {
        WorldSettings settings = new WorldSettings();
        settings.mapsX = readInt(root, "maps_x", settings.mapsX);
        settings.mapsZ = readInt(root, "maps_z", settings.mapsZ);
        settings.placementOrigin = BlockCoordinate.fromJson(root.getAsJsonObject("placement_origin"), settings.placementOrigin);
        settings.pasteLoadCenter = Coordinate.fromJsonOrNull(root.get("paste_load_center"));
        settings.clearFirst = BlockCoordinate.fromJson(root.getAsJsonObject("clear_first"), settings.clearFirst);
        settings.clearSecond = BlockCoordinate.fromJson(root.getAsJsonObject("clear_second"), settings.clearSecond);
        settings.camera = Camera.fromJson(root.getAsJsonObject("camera"), settings.camera);
        settings.stickSource = SlotPosition.fromJson(root.getAsJsonObject("stick_source"), settings.stickSource);
        if (root.has("open_settings_key") && !root.get("open_settings_key").isJsonNull()) {
            settings.openSettingsKey = root.get("open_settings_key").getAsString();
        }
        JsonArray mapArray = root.getAsJsonArray("maps");
        if (mapArray != null) {
            for (JsonElement element : mapArray) {
                if (element.isJsonObject()) {
                    settings.maps.add(MapSettings.fromJson(element.getAsJsonObject()));
                }
            }
        }
        settings.normalize();
        return settings;
    }

    private static int readInt(JsonObject object, String key, int fallback) {
        return object != null && object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsInt() : fallback;
    }

    private static double readDouble(JsonObject object, String key, double fallback) {
        return object != null && object.has(key) && !object.get(key).isJsonNull()
                ? object.get(key).getAsDouble() : fallback;
    }

    private static Double readFiniteDoubleOrNull(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            return null;
        }
        try {
            double value = object.get(key).getAsDouble();
            return Double.isFinite(value) ? value : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public static final class BlockCoordinate {
        public int x;
        public int y;
        public int z;

        public BlockCoordinate(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        private JsonObject toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("x", x);
            object.addProperty("y", y);
            object.addProperty("z", z);
            return object;
        }

        private static BlockCoordinate fromJson(JsonObject object, BlockCoordinate fallback) {
            if (object == null) {
                return fallback;
            }
            return new BlockCoordinate(readInt(object, "x", fallback.x), readInt(object, "y", fallback.y),
                    readInt(object, "z", fallback.z));
        }
    }

    /** A fractional block position. {@code null} at the owning field means unset. */
    public static final class Coordinate {
        public double x;
        public double y;
        public double z;

        public Coordinate(double x, double y, double z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        private JsonObject toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("x", x);
            object.addProperty("y", y);
            object.addProperty("z", z);
            return object;
        }

        /**
         * Missing, partial, malformed, or non-finite input remains unconfigured.
         * It is never replaced with a guessed 0/0/0 centre.
         */
        private static Coordinate fromJsonOrNull(JsonElement element) {
            if (element == null || !element.isJsonObject()) {
                return null;
            }
            JsonObject object = element.getAsJsonObject();
            Double x = readFiniteDoubleOrNull(object, "x");
            Double y = readFiniteDoubleOrNull(object, "y");
            Double z = readFiniteDoubleOrNull(object, "z");
            return x == null || y == null || z == null ? null : new Coordinate(x, y, z);
        }
    }

    public static final class Camera {
        public double x;
        public double y;
        public double z;
        public float yaw;
        public float pitch;

        public Camera(double x, double y, double z, float yaw, float pitch) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        private JsonObject toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("x", x);
            object.addProperty("y", y);
            object.addProperty("z", z);
            object.addProperty("yaw", yaw);
            object.addProperty("pitch", pitch);
            return object;
        }

        private static Camera fromJson(JsonObject object, Camera fallback) {
            if (object == null) {
                return fallback;
            }
            return new Camera(readDouble(object, "x", fallback.x), readDouble(object, "y", fallback.y),
                    readDouble(object, "z", fallback.z), (float) readDouble(object, "yaw", fallback.yaw),
                    (float) readDouble(object, "pitch", fallback.pitch));
        }
    }

    public static final class SlotPosition {
        public int row;
        public int column;

        public SlotPosition(int row, int column) {
            this.row = row;
            this.column = column;
        }

        public boolean isValid() {
            return row >= 1 && row <= 4 && column >= 1 && column <= 9;
        }

        /** Converts the visible row/column into {@link net.minecraft.entity.player.PlayerInventory} index. */
        public int inventoryIndex() {
            if (!isValid()) {
                throw new IllegalArgumentException("背包格必须是第 1–4 行、第 1–9 列。");
            }
            return row == 4 ? column - 1 : 9 + (row - 1) * 9 + column - 1;
        }

        public String displayName() {
            return "第 " + row + " 行 第 " + column + " 列";
        }

        private JsonObject toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("row", row);
            object.addProperty("column", column);
            return object;
        }

        private static SlotPosition fromJson(JsonObject object, SlotPosition fallback) {
            if (object == null) {
                return fallback;
            }
            return new SlotPosition(readInt(object, "row", fallback.row), readInt(object, "column", fallback.column));
        }
    }

    public static final class MapSettings {
        public int mapId;
        public SlotPosition source = new SlotPosition(1, 1);
        /**
         * Exact player position used to refresh this map. These deliberately use doubles:
         * map boundaries commonly fall between block centres, and {@code /tp} accepts
         * fractional coordinates.
         */
        public double refreshX;
        public double refreshY;
        public double refreshZ;

        public MapSettings() {
        }

        public MapSettings(int mapId, SlotPosition source, double refreshX, double refreshY, double refreshZ) {
            this.mapId = mapId;
            this.source = source;
            this.refreshX = refreshX;
            this.refreshY = refreshY;
            this.refreshZ = refreshZ;
        }

        private void normalize() {
            if (source == null) {
                source = new SlotPosition(1, 1);
            }
        }

        private JsonObject toJson() {
            JsonObject object = new JsonObject();
            object.addProperty("map_id", mapId);
            object.add("source", source.toJson());
            object.addProperty("refresh_x", refreshX);
            object.addProperty("refresh_y", refreshY);
            object.addProperty("refresh_z", refreshZ);
            return object;
        }

        private static MapSettings fromJson(JsonObject object) {
            MapSettings settings = new MapSettings();
            settings.mapId = readInt(object, "map_id", 0);
            settings.source = SlotPosition.fromJson(object.getAsJsonObject("source"), settings.source);
            // getAsDouble remains backwards-compatible with existing integer-only settings files.
            settings.refreshX = readDouble(object, "refresh_x", 0);
            settings.refreshY = readDouble(object, "refresh_y", 0);
            settings.refreshZ = readDouble(object, "refresh_z", 0);
            settings.normalize();
            return settings;
        }
    }
}

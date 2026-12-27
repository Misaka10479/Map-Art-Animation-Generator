// SPDX-License-Identifier: LGPL-3.0-only
package com.mystikus.mapanimation;

import fi.dy.masa.malilib.config.options.ConfigHotkey;
import fi.dy.masa.malilib.event.InputEventHandler;
import fi.dy.masa.malilib.hotkeys.IHotkey;
import fi.dy.masa.malilib.hotkeys.IKeybind;
import fi.dy.masa.malilib.hotkeys.IKeybindManager;
import fi.dy.masa.malilib.hotkeys.IKeybindProvider;
import fi.dy.masa.malilib.hotkeys.KeyAction;
import fi.dy.masa.malilib.hotkeys.KeybindMulti;

import java.util.List;

/** MaLiLib-backed, rebindable entry point for the settings screen. */
public final class MapAnimationKeybinds implements IKeybindProvider {
    private static final String MOD_NAME = "地图画动画生成器";
    private static final String CATEGORY = "地图画动画生成器";
    private static final ConfigHotkey OPEN_SETTINGS = new ConfigHotkey("open_settings", "U");
    private static final MapAnimationKeybinds INSTANCE = new MapAnimationKeybinds();
    private static boolean registered;
    /**
     * MaLiLib iterates its keybind multimap while it dispatches a key press.  Calling
     * updateUsedKeys() from a hotkey callback mutates that same multimap and crashes
     * with ConcurrentModificationException.  Defer the rebuild to the tail of the
     * next client tick instead.
     */
    private static boolean usedKeysUpdatePending;

    private MapAnimationKeybinds() {
    }

    public static void register() {
        OPEN_SETTINGS.getKeybind().setCallback((action, keybind) -> {
            if (action == KeyAction.PRESS) {
                MapAnimationClient.openSettingsScreen();
                return true;
            }
            return false;
        });
        // Register immediately. Depending on Fabric's entrypoint order, MaLiLib may
        // already have called InitializationHandler.onGameInitDone() by the time this
        // client initializer runs; registering only a deferred handler would then make
        // the first-launch U key silently do nothing.
        if (!registered) {
            InputEventHandler.getKeybindManager().registerKeybindProvider(INSTANCE);
            InputEventHandler.getKeybindManager().updateUsedKeys();
            registered = true;
        }
    }

    public static String displayName() {
        return OPEN_SETTINGS.getKeybind().getKeysDisplayString();
    }

    public static String serializedValue() {
        return OPEN_SETTINGS.getStringValue();
    }

    public static void applySerializedValue(String value) {
        String candidate = value == null || value.isBlank() ? "U" : value;
        if (candidate.equals(OPEN_SETTINGS.getStringValue())) {
            return;
        }
        OPEN_SETTINGS.setValueFromString(candidate);
        if (registered) {
            usedKeysUpdatePending = true;
        }
    }

    /**
     * Must run outside MaLiLib's keyboard callback.  MapAnimationClient invokes this
     * from its MinecraftClient.tick tail mixin.
     */
    public static void flushPendingKeybindUpdate() {
        if (!registered || !usedKeysUpdatePending) {
            return;
        }
        usedKeysUpdatePending = false;
        InputEventHandler.getKeybindManager().updateUsedKeys();
    }

    public static String setFromKeyCode(int keyCode) {
        String serialized = KeybindMulti.getStorageStringForKeyCode(keyCode);
        if (serialized == null || serialized.isBlank()) {
            throw new IllegalArgumentException("无法将该按键设为打开菜单的快捷键。");
        }
        applySerializedValue(serialized);
        return serializedValue();
    }

    @Override
    public void addKeysToMap(IKeybindManager manager) {
        manager.addKeybindToMap(OPEN_SETTINGS.getKeybind());
    }

    @Override
    public void addHotkeys(IKeybindManager manager) {
        manager.addHotkeysForCategory(MOD_NAME, CATEGORY, List.<IHotkey>of(OPEN_SETTINGS));
    }

    public static IKeybind keybind() {
        return OPEN_SETTINGS.getKeybind();
    }
}

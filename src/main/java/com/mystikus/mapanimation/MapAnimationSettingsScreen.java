// SPDX-License-Identifier: LGPL-3.0-only
package com.mystikus.mapanimation;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

/** Native Minecraft-style settings screen. Values are saved only for the active singleplayer world. */
public final class MapAnimationSettingsScreen extends Screen {
    private enum Page { HOME, COORDINATES, MAPS }

    private final Screen parent;
    private final WorldSettings settings;
    private final List<FieldCommitter> fieldCommitters = new ArrayList<>();
    private final List<Label> labels = new ArrayList<>();
    private Page page = Page.HOME;
    private int mapIndex;
    private String rangeStart = "";
    private String rangeEnd = "";
    private TextFieldWidget rangeStartField;
    private TextFieldWidget rangeEndField;
    private boolean capturingKeybind;
    private String status = "";
    private int statusY;

    public MapAnimationSettingsScreen(Screen parent, WorldSettings settings) {
        super(Text.literal("地图画动画生成器"));
        this.parent = parent;
        this.settings = settings;
    }

    @Override
    protected void init() {
        fieldCommitters.clear();
        labels.clear();
        if (page == Page.HOME) {
            initHome();
        } else if (page == Page.COORDINATES) {
            initCoordinates();
        } else {
            initMaps();
        }
    }

    private void initHome() {
        if (rangeStart.isBlank() && rangeEnd.isBlank()) {
            scanRange(false);
        }
        int left = Math.max(8, width / 2 - 155);
        addButton(left, 60, 150, 20, "坐标选项", button -> switchPage(Page.COORDINATES));
        addButton(left, 86, 150, 20, "地图选项", button -> switchPage(Page.MAPS));
        String keyText = capturingKeybind ? "按下新的打开按键…" : "打开按键：" + MapAnimationKeybinds.displayName();
        addButton(left, 112, 150, 20, keyText, button -> {
            rememberRange();
            capturingKeybind = true;
            clearAndInit();
        });

        if (width >= 460) {
            int bottom = height - 54;
            int controlsLeft = width / 2 - 211;
            label(controlsLeft, bottom - 12, "起始帧");
            rangeStartField = plainField(controlsLeft, bottom, 64, rangeStart, 10);
            label(controlsLeft + 70, bottom - 12, "结束帧");
            rangeEndField = plainField(controlsLeft + 70, bottom, 64, rangeEnd, 10);
            addButton(controlsLeft + 140, bottom, 132, 20, "扫描蓝图范围", button -> scanAndRebuild());
            addButton(controlsLeft + 280, bottom, 68, 20, "开始", button -> run());
            addButton(controlsLeft + 354, bottom, 68, 20, "停止", button -> AutomationController.stopFromScreen());
            statusY = bottom - 30;
        } else {
            // At high GUI scale Minecraft can have only 320 logical pixels. Keep every
            // control on-screen by using two compact rows rather than clipping Start.
            int inputWidth = 54;
            int scanWidth = Math.max(88, Math.min(122, width - 8 - inputWidth * 2 - 18));
            int stripWidth = inputWidth * 2 + scanWidth + 12;
            int controlsLeft = Math.max(8, (width - stripWidth) / 2);
            int row = height - 76;
            label(controlsLeft, row - 12, "起始帧");
            rangeStartField = plainField(controlsLeft, row, inputWidth, rangeStart, 10);
            label(controlsLeft + inputWidth + 6, row - 12, "结束帧");
            rangeEndField = plainField(controlsLeft + inputWidth + 6, row, inputWidth, rangeEnd, 10);
            addButton(controlsLeft + inputWidth * 2 + 12, row, scanWidth, 20, "扫描蓝图范围", button -> scanAndRebuild());
            addButton(width / 2 - 73, row + 26, 70, 20, "开始", button -> run());
            addButton(width / 2 + 3, row + 26, 70, 20, "停止", button -> AutomationController.stopFromScreen());
            statusY = row - 30;
        }
        if (capturingKeybind) {
            status = "按 Esc 取消。";
        }
    }

    private void initCoordinates() {
        if (width < 330) {
            initCompactCoordinates();
            return;
        }
        int left = width / 2 - 160;
        int right = width / 2 + 5;
        int y = 52;
        label(left, y, "固定机位");
        coordinateDoubleRow(left, y + 13, "X", "Y", "Z", settings.camera.x, settings.camera.y, settings.camera.z,
                value -> settings.camera.x = value, value -> settings.camera.y = value, value -> settings.camera.z = value);
        doubleField(left, y + 41, 72, "朝向", settings.camera.yaw, value -> settings.camera.yaw = (float) value);
        doubleField(left + 82, y + 41, 72, "俯仰", settings.camera.pitch, value -> settings.camera.pitch = (float) value);

        label(right, y, "清场坐标");
        coordinateIntRow(right, y + 13, "A · X", "Y", "Z", settings.clearFirst.x, settings.clearFirst.y, settings.clearFirst.z,
                value -> settings.clearFirst.x = value, value -> settings.clearFirst.y = value, value -> settings.clearFirst.z = value);
        coordinateIntRow(right, y + 41, "B · X", "Y", "Z", settings.clearSecond.x, settings.clearSecond.y, settings.clearSecond.z,
                value -> settings.clearSecond.x = value, value -> settings.clearSecond.y = value, value -> settings.clearSecond.z = value);

        label(left, y + 86, "蓝图放置");
        coordinateIntRow(left, y + 99, "X", "Y", "Z", settings.placementOrigin.x, settings.placementOrigin.y, settings.placementOrigin.z,
                value -> settings.placementOrigin.x = value, value -> settings.placementOrigin.y = value, value -> settings.placementOrigin.z = value);
        label(right, y + 86, "蓝图加载中心");
        optionalCoordinateDoubleRow(right, y + 99, "X", "Y", "Z", settings.pasteLoadCenter,
                value -> settings.pasteLoadCenter = value);
        addButton(width / 2 - 75, height - 30, 150, 20, "完成", button -> switchPage(Page.HOME));
    }

    private void initCompactCoordinates() {
        // Minecraft's minimum practical GUI width is normally 320 logical pixels.
        // At that size two narrow columns keep the new loading-centre row above the
        // completion button instead of extending the page below the screen.
        if (width >= 315) {
            int left = (width - 315) / 2;
            int right = left + 161;
            int y = 34;
            label(left, y, "固定机位");
            coordinateDoubleRow(left, y + 13, "X", "Y", "Z", settings.camera.x, settings.camera.y, settings.camera.z,
                    value -> settings.camera.x = value, value -> settings.camera.y = value, value -> settings.camera.z = value);
            doubleField(left, y + 41, 72, "朝向", settings.camera.yaw, value -> settings.camera.yaw = (float) value);
            doubleField(left + 82, y + 41, 72, "俯仰", settings.camera.pitch, value -> settings.camera.pitch = (float) value);

            label(right, y, "清场坐标");
            coordinateIntRow(right, y + 13, "A · X", "Y", "Z", settings.clearFirst.x, settings.clearFirst.y, settings.clearFirst.z,
                    value -> settings.clearFirst.x = value, value -> settings.clearFirst.y = value, value -> settings.clearFirst.z = value);
            coordinateIntRow(right, y + 41, "B · X", "Y", "Z", settings.clearSecond.x, settings.clearSecond.y, settings.clearSecond.z,
                    value -> settings.clearSecond.x = value, value -> settings.clearSecond.y = value, value -> settings.clearSecond.z = value);

            label(left, y + 76, "蓝图放置");
            coordinateIntRow(left, y + 89, "X", "Y", "Z", settings.placementOrigin.x, settings.placementOrigin.y, settings.placementOrigin.z,
                    value -> settings.placementOrigin.x = value, value -> settings.placementOrigin.y = value, value -> settings.placementOrigin.z = value);
            label(right, y + 76, "蓝图加载中心");
            optionalCoordinateDoubleRow(right, y + 89, "X", "Y", "Z", settings.pasteLoadCenter,
                    value -> settings.pasteLoadCenter = value);
            addButton(width / 2 - 75, height - 30, 150, 20, "完成", button -> switchPage(Page.HOME));
            return;
        }

        // Extremely narrow custom windows cannot fit two coordinate rows side by
        // side. Keep the layout vertical and position the completion button after
        // the final row so it never overlaps an editable field.
        int left = Math.max(8, (width - 154) / 2);
        int y = 18;
        label(left, y, "固定机位");
        coordinateDoubleRow(left, y + 13, "X", "Y", "Z", settings.camera.x, settings.camera.y, settings.camera.z,
                value -> settings.camera.x = value, value -> settings.camera.y = value, value -> settings.camera.z = value);
        doubleField(left, y + 41, 72, "朝向", settings.camera.yaw, value -> settings.camera.yaw = (float) value);
        doubleField(left + 82, y + 41, 72, "俯仰", settings.camera.pitch, value -> settings.camera.pitch = (float) value);
        label(left, y + 76, "清场坐标");
        coordinateIntRow(left, y + 89, "A · X", "Y", "Z", settings.clearFirst.x, settings.clearFirst.y, settings.clearFirst.z,
                value -> settings.clearFirst.x = value, value -> settings.clearFirst.y = value, value -> settings.clearFirst.z = value);
        coordinateIntRow(left, y + 117, "B · X", "Y", "Z", settings.clearSecond.x, settings.clearSecond.y, settings.clearSecond.z,
                value -> settings.clearSecond.x = value, value -> settings.clearSecond.y = value, value -> settings.clearSecond.z = value);
        label(left, y + 152, "蓝图放置");
        coordinateIntRow(left, y + 165, "X", "Y", "Z", settings.placementOrigin.x, settings.placementOrigin.y, settings.placementOrigin.z,
                value -> settings.placementOrigin.x = value, value -> settings.placementOrigin.y = value, value -> settings.placementOrigin.z = value);
        label(left, y + 200, "蓝图加载中心");
        optionalCoordinateDoubleRow(left, y + 213, "X", "Y", "Z", settings.pasteLoadCenter,
                value -> settings.pasteLoadCenter = value);
        addButton(width / 2 - 75, Math.max(height - 30, y + 241), 150, 20, "完成", button -> switchPage(Page.HOME));
    }

    private void initMaps() {
        settings.normalize();
        mapIndex = Math.max(0, Math.min(mapIndex, settings.mapCount() - 1));
        WorldSettings.MapSettings map = settings.maps.get(mapIndex);
        int left = Math.max(8, width / 2 - 155);
        int y = 46;
        intField(left, y, 72, "m（X 方向）", settings.mapsX, value -> settings.mapsX = value);
        intField(left + 82, y, 72, "n（Z 方向）", settings.mapsZ, value -> settings.mapsZ = value);
        label(left + 165, y - 12, "地图 " + (mapIndex + 1) + " / " + settings.mapCount()
                + "　·　X " + (mapIndex % settings.mapsX + 1) + "，Z " + (mapIndex / settings.mapsX + 1));
        addButton(left, y + 28, 42, 20, "<", button -> stepMap(-1));
        addButton(left + 48, y + 28, 42, 20, ">", button -> stepMap(1));

        intField(left, y + 66, 100, "地图 ID", map.mapId, value -> map.mapId = value);
        label(left, y + 94, "地图来源格　第");
        intField(left + 93, y + 88, 40, "", map.source.row, value -> map.source.row = value);
        label(left + 136, y + 94, "行　第");
        intField(left + 174, y + 88, 40, "", map.source.column, value -> map.source.column = value);
        label(left + 217, y + 94, "列");

        label(left, y + 128, "刷新点");
        coordinateDoubleRow(left, y + 141, "X", "Y", "Z", map.refreshX, map.refreshY, map.refreshZ,
                value -> map.refreshX = value, value -> map.refreshY = value, value -> map.refreshZ = value);

        label(left, y + 177, "木棍来源格　第");
        intField(left + 93, y + 171, 40, "", settings.stickSource.row, value -> settings.stickSource.row = value);
        label(left + 136, y + 177, "行　第");
        intField(left + 174, y + 171, 40, "", settings.stickSource.column, value -> settings.stickSource.column = value);
        label(left + 217, y + 177, "列");
        addButton(width / 2 - 75, height - 30, 150, 20, "完成", button -> switchPage(Page.HOME));
    }

    private void stepMap(int delta) {
        if (!commitFields()) return;
        settings.normalize();
        mapIndex = Math.floorMod(mapIndex + delta, settings.mapCount());
        clearAndInit();
    }

    private void run() {
        rememberRange();
        if (!commitFields() || !saveSettings()) return;
        var game = client;
        var server = game.getServer();
        var a = settings.clearFirst;
        var b = settings.clearSecond;
        String warning = "每帧将清空 (%d, %d, %d) 到 (%d, %d, %d) 并粘贴蓝图。停止无法撤销，请先备份。"
                .formatted(a.x, a.y, a.z, b.x, b.y, b.z);
        game.setScreen(new net.minecraft.client.gui.screen.ConfirmScreen(confirmed -> {
            if (server == null || server != game.getServer()) {
                game.setScreen(null);
                return;
            }
            game.setScreen(this);
            if (confirmed && AutomationController.startFromScreen(rangeStart, rangeEnd, settings)) {
                game.setScreen(null);
            }
        }, Text.literal("确认清场并开始？"), Text.literal(warning),
                Text.literal("清场并开始"), Text.literal("返回检查")));
    }

    private void scanRange(boolean notify) {
        try {
            FrameCatalog.FrameRange range = AutomationController.scanFrames();
            rangeStart = Integer.toString(range.first());
            rangeEnd = Integer.toString(range.last());
            status = "已扫描到 " + range.first() + "–" + range.last();
            if (notify) MapAnimationClient.notifyPlayer(status);
        } catch (Exception e) {
            status = "扫描失败：" + safeMessage(e);
            if (notify) MapAnimationClient.notifyPlayer(status);
        }
    }

    private void scanAndRebuild() {
        rememberRange();
        scanRange(true);
        clearAndInit();
    }

    private void switchPage(Page next) {
        rememberRange();
        if (!commitFields()) return;
        settings.normalize();
        page = next;
        capturingKeybind = false;
        clearAndInit();
    }

    private void rememberRange() {
        if (rangeStartField != null) rangeStart = rangeStartField.getText();
        if (rangeEndField != null) rangeEnd = rangeEndField.getText();
    }

    private boolean commitFields() {
        try {
            for (FieldCommitter committer : fieldCommitters) committer.commit();
            settings.normalize();
            return true;
        } catch (IllegalArgumentException e) {
            status = e.getMessage();
            return false;
        }
    }

    private boolean saveSettings() {
        try {
            settings.openSettingsKey = MapAnimationKeybinds.serializedValue();
            MapAnimationClient.saveWorldSettings(MinecraftClient.getInstance(), settings);
            return true;
        } catch (Exception e) {
            status = "无法保存设置：" + safeMessage(e);
            MapAnimationClient.notifyPlayer(status);
            return false;
        }
    }

    private void coordinateDoubleRow(int x, int y, String xLabel, String yLabel, String zLabel,
                               double xValue, double yValue, double zValue,
                               DoubleConsumer setX, DoubleConsumer setY, DoubleConsumer setZ) {
        doubleField(x, y, 48, xLabel, xValue, setX);
        doubleField(x + 53, y, 48, yLabel, yValue, setY);
        doubleField(x + 106, y, 48, zLabel, zValue, setZ);
    }

    /**
     * A nullable XYZ row. All three fields must be blank (not configured) or all
     * three must be valid finite coordinates; a partial value must never become a
     * made-up centre coordinate.
     */
    private void optionalCoordinateDoubleRow(int x, int y, String xLabel, String yLabel, String zLabel,
                                             WorldSettings.Coordinate initial,
                                             Consumer<WorldSettings.Coordinate> consumer) {
        if (!xLabel.isEmpty()) label(x, y - 12, xLabel);
        if (!yLabel.isEmpty()) label(x + 53, y - 12, yLabel);
        if (!zLabel.isEmpty()) label(x + 106, y - 12, zLabel);
        TextFieldWidget xField = plainField(x, y, 48, initial == null ? "" : trimDouble(initial.x), 20);
        TextFieldWidget yField = plainField(x + 53, y, 48, initial == null ? "" : trimDouble(initial.y), 20);
        TextFieldWidget zField = plainField(x + 106, y, 48, initial == null ? "" : trimDouble(initial.z), 20);
        fieldCommitters.add(() -> {
            String xText = xField.getText().trim();
            String yText = yField.getText().trim();
            String zText = zField.getText().trim();
            boolean xBlank = xText.isEmpty();
            boolean yBlank = yText.isEmpty();
            boolean zBlank = zText.isEmpty();
            if (xBlank && yBlank && zBlank) {
                consumer.accept(null);
                return;
            }
            if (xBlank || yBlank || zBlank) {
                throw new IllegalArgumentException("蓝图加载中心的 X/Y/Z 必须全部填写，或全部留空。");
            }
            consumer.accept(new WorldSettings.Coordinate(
                    parseDouble(xText, xLabel), parseDouble(yText, yLabel), parseDouble(zText, zLabel)));
        });
    }

    private void coordinateIntRow(int x, int y, String xLabel, String yLabel, String zLabel,
                               int xValue, int yValue, int zValue,
                               IntConsumer setX, IntConsumer setY, IntConsumer setZ) {
        intField(x, y, 48, xLabel, xValue, setX);
        intField(x + 53, y, 48, yLabel, yValue, setY);
        intField(x + 106, y, 48, zLabel, zValue, setZ);
    }

    private TextFieldWidget intField(int x, int y, int width, String label, int initial, IntConsumer consumer) {
        if (!label.isEmpty()) label(x, y - 12, label);
        TextFieldWidget field = plainField(x, y, width, Integer.toString(initial), 16);
        fieldCommitters.add(() -> consumer.accept(parseInt(field.getText(), label.isEmpty() ? "数值" : label)));
        return field;
    }

    private TextFieldWidget doubleField(int x, int y, int width, String label, double initial, DoubleConsumer consumer) {
        if (!label.isEmpty()) label(x, y - 12, label);
        TextFieldWidget field = plainField(x, y, width, trimDouble(initial), 20);
        fieldCommitters.add(() -> consumer.accept(parseDouble(field.getText(), label.isEmpty() ? "数值" : label)));
        return field;
    }

    private TextFieldWidget plainField(int x, int y, int width, String text, int maxLength) {
        TextFieldWidget field = new TextFieldWidget(textRenderer, x, y, width, 20, Text.empty());
        field.setText(text);
        field.setMaxLength(maxLength);
        return addDrawableChild(field);
    }

    private void addButton(int x, int y, int width, int height, String text, Consumer<ButtonWidget> action) {
        addDrawableChild(ButtonWidget.builder(Text.literal(text), action::accept).dimensions(x, y, width, height).build());
    }

    private void label(int x, int y, String text) {
        labels.add(new Label(x, y, Text.literal(text)));
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (capturingKeybind) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                capturingKeybind = false;
            } else {
                try {
                    settings.openSettingsKey = MapAnimationKeybinds.setFromKeyCode(keyCode);
                    capturingKeybind = false;
                    saveSettings();
                } catch (Exception e) {
                    status = "无法设置按键：" + safeMessage(e);
                }
            }
            clearAndInit();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void close() {
        rememberRange();
        if (!commitFields() || !saveSettings()) return;
        client.setScreen(parent);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderInGameBackground(context);
        context.drawCenteredTextWithShadow(textRenderer, pageTitle(), width / 2, 18, 0xFFFFFF);
        super.render(context, mouseX, mouseY, delta);
        for (Label label : labels) {
            context.drawTextWithShadow(textRenderer, label.text(), label.x(), label.y(), 0xE0E0E0);
        }
        if (!status.isBlank()) {
            context.drawCenteredTextWithShadow(textRenderer, status, width / 2, statusY > 0 ? statusY : height - 78, 0xFFFF55);
        }
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    private String pageTitle() {
        return switch (page) {
            case HOME -> "地图画动画生成器";
            case COORDINATES -> "坐标选项";
            case MAPS -> "地图选项";
        };
    }

    private static int parseInt(String value, String label) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + "必须是整数。");
        }
    }

    private static double parseDouble(String value, String label) {
        try {
            double parsed = Double.parseDouble(value.trim());
            if (!Double.isFinite(parsed)) {
                throw new IllegalArgumentException(label + "必须是有限数字。");
            }
            return parsed;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + "必须是数字。");
        }
    }

    private static String trimDouble(double value) {
        if (value == Math.rint(value)) return Integer.toString((int) value);
        return Double.toString(value);
    }

    private static String safeMessage(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }

    @FunctionalInterface
    private interface FieldCommitter {
        void commit();
    }

    private record Label(int x, int y, Text text) {
    }
}

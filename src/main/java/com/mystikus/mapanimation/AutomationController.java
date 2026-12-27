// SPDX-License-Identifier: LGPL-3.0-only
package com.mystikus.mapanimation;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import fi.dy.masa.litematica.config.Configs;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.data.SchematicHolder;
import fi.dy.masa.litematica.scheduler.ITask;
import fi.dy.masa.litematica.scheduler.TaskScheduler;
import fi.dy.masa.litematica.scheduler.tasks.TaskPasteSchematicPerChunkDirect;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementManager;
import fi.dy.masa.malilib.util.LayerMode;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.MapIdComponent;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.network.packet.s2c.play.UpdateSelectedSlotS2CPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;
import net.minecraft.util.Hand;
import net.minecraft.util.Util;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.profiler.Profiler;
import net.minecraft.world.GameRules;
import net.minecraft.world.World;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Manually started, client-side state machine for a map-animation render. */
public final class AutomationController {
    private static final AutomationController INSTANCE = new AutomationController();
    private static final long ARM_DURATION_MS = 30_000L;
    private static final int PASTE_LOAD_TICKS = 40;
    /**
     * Extra client ticks after every clear-area chunk has appeared.  A chunk can
     * be present before all of its block/entity data has reached the client, so
     * starting /fill on the first positive is unnecessarily racy.
     */
    private static final int INITIAL_CLEAR_CHUNK_STABLE_TICKS = 40;
    private static final int MAP_REFRESH_TICKS = 100;
    private static final int CHUNK_LOAD_TIMEOUT_TICKS = 600;
    // Give map data at the fixed camera position three seconds to finish refreshing (20 TPS).
    private static final int CAMERA_SETTLE_TICKS = 60;
    private static final int SCREENSHOT_TIMEOUT_TICKS = 400;
    private static final long MAX_CLEAR_COMMANDS = 100_000L;
    /** Final names held by screenshot writers that Minecraft has not called back yet. */
    private static final Set<Path> RESERVED_SCREENSHOT_TARGETS = new HashSet<>();

    private enum State {
        IDLE, TELEPORT_TO_INITIAL_CLEAR_CENTER, WAIT_FOR_INITIAL_CLEAR_CHUNKS, CLEARING,
        PREPARING_PASTE, TELEPORT_TO_PASTE_CENTER, WAIT_FOR_PASTE_CHUNKS, PASTING,
        RESTORING_TOOL, MOVING_MAP_TO_HOTBAR, WAIT_AFTER_SELECTING_MAP, TELEPORT_TO_MAP,
        WAIT_FOR_MAP_CHUNK, WAITING_FOR_MAP_REFRESH, RESTORING_MAP, TELEPORT_TO_CAMERA, WAITING_FOR_CAMERA,
        HIDE_HUD_SETTLE, WAITING_FOR_SCREENSHOT
    }

    private State state = State.IDLE;
    private RunConfiguration config;
    /** Integrated server that owns the active run; never run its actions in another world. */
    private MinecraftServer runServer;
    private List<FrameCatalog.FrameRef> frames = List.of();
    private int frameIndex;
    private FrameCatalog.FrameRef currentFrame;
    private String completedRangeText = "";
    /**
     * Read by the integrated-server executor as well as the client thread.
     * A queued action must never outlive the run that created it.
     */
    private volatile UUID runId;
    private long armedUntilMillis;
    private int stateTicks;
    private int waitTicks;
    private int clearCommandIndex;
    private List<String> clearCommands = List.of();
    private int mapIndex;
    private RunConfiguration.MapRefresh activeMap;
    private boolean commandPending;
    private boolean originalHudHidden;
    private boolean hudWasChanged;
    private boolean pasteTaskComplete;
    private ITask ownPasteTask;
    private LitematicaSchematic currentSchematic;
    private boolean currentSchematicWasLoaded;
    private SchematicPlacement currentPlacement;
    private double pasteCenterX;
    private double pasteCenterY;
    private double pasteCenterZ;
    private boolean screenshotCallbackReceived;
    private String screenshotCallbackMessage = "";
    private Path pendingScreenshotPath;
    private int originalSelectedSlot;
    private int toolRuntimeSlot = -1;
    private boolean toolMoved;
    private boolean restoringInventory;
    /** Blocks a new run until the old server-side Litematica task has been removed. */
    private volatile boolean pasteTaskCancellationPending;

    private AutomationController() {
    }

    public static void handleChatCommand(String command) {
        INSTANCE.handleCommand(command);
    }

    public static void tick(MinecraftClient client) {
        INSTANCE.tickInternal(client);
    }

    /** Ensures a run from one integrated server can never continue in another world. */
    public static void onClientServerChanged(MinecraftServer currentServer) {
        INSTANCE.handleClientServerChanged(currentServer);
    }

    /** Used by the settings screen. Clicking Start is the user's explicit start confirmation. */
    public static boolean startFromScreen(String startText, String endText, WorldSettings settings) {
        return INSTANCE.startWithSettings(startText, endText, settings);
    }

    public static void stopFromScreen() {
        INSTANCE.stop("收到停止请求。已完成的清场/粘贴不会自动回滚。", true);
    }

    public static boolean isRunning() {
        return INSTANCE.state != State.IDLE || INSTANCE.restoringInventory || INSTANCE.pasteTaskCancellationPending;
    }

    public static FrameCatalog.FrameRange scanFrames() throws IOException {
        Path schematicDirectory = FabricLoader.getInstance().getGameDir().resolve("schematics");
        return FrameCatalog.scan(schematicDirectory).range();
    }

    private void handleClientServerChanged(MinecraftServer currentServer) {
        // This callback runs before the controller tick. A direct A -> B world change
        // may not expose an intermediate null server tick, so relying on tickInternal's
        // usual "world closed" check would let A's fill/tp actions run in B.
        if (runServer != null && runServer != currentServer) {
            abortForWorldChange(currentServer);
        }
        // A queued restore belongs to the previous server. It must not keep the new
        // world locked, and its callback verifies the captured server before selecting
        // a hotbar slot on the client.
        restoringInventory = false;
        pasteTaskCancellationPending = false;
    }

    /** Cancels only the old server's work; it never touches the new world's inventory. */
    private void abortForWorldChange(MinecraftServer newServer) {
        UUID oldRun = runId;
        MinecraftServer oldServer = runServer;
        ITask task = ownPasteTask;
        runId = null;
        commandPending = false;
        if (task != null && oldServer != null) {
            try {
                oldServer.execute(() -> {
                    try {
                        TaskScheduler.getInstanceServer().removeTask(task);
                    } catch (RuntimeException e) {
                        MapAnimationClient.LOGGER.warn("Could not remove paste task after world change", e);
                    }
                });
            } catch (RuntimeException e) {
                MapAnimationClient.LOGGER.warn("Could not queue paste cancellation after world change", e);
            }
        }
        cleanupCurrentPlacement();
        restoreHud(MinecraftClient.getInstance());
        resetRunState();
        restoringInventory = false;
        pasteTaskCancellationPending = false;
        if (oldRun != null) {
            if (newServer != null && MinecraftClient.getInstance().player != null) {
                tell("检测到世界切换，已停止上一个世界的流程；为避免改动新世界背包，请返回旧世界检查临时物品。", false);
            }
            MapAnimationClient.LOGGER.info("Automation run {} aborted because the integrated server changed", oldRun);
        }
    }

    private void handleCommand(String rawCommand) {
        String[] parts = rawCommand.trim().split("\\s+");
        if (parts.length == 0 || !parts[0].equalsIgnoreCase("mapanim")) {
            return;
        }
        if (parts.length == 1 || parts[1].equalsIgnoreCase("help")) {
            tell("指令：/mapanim status；/mapanim arm；/mapanim start [起始帧 [结束帧]]；/mapanim stop。设置面板按 U 打开；面板的开始按钮不需要 arm。", false);
            return;
        }
        switch (parts[1].toLowerCase(Locale.ROOT)) {
            case "status" -> reportStatus();
            case "arm" -> arm();
            case "start" -> startFromCommand(parts);
            case "stop" -> stop("收到停止指令。已完成的清场/粘贴不会自动回滚。", true);
            case "disarm", "cancel" -> {
                armedUntilMillis = 0L;
                tell("已取消启动确认。", false);
            }
            default -> tell("未知指令。输入 /mapanim help 查看用法。", false);
        }
    }

    private void arm() {
        if (state != State.IDLE || restoringInventory || pasteTaskCancellationPending) {
            tell("自动流程正在运行或正在恢复背包。", false);
            return;
        }
        armedUntilMillis = Util.getMeasuringTimeMs() + ARM_DURATION_MS;
        tell("已临时确认启动（30 秒有效）。请输入 /mapanim start [起始帧 [结束帧]]。", false);
    }

    private void startFromCommand(String[] parts) {
        if (parts.length > 4) {
            tell("用法：/mapanim start [起始帧 [结束帧]]", false);
            return;
        }
        if (Util.getMeasuringTimeMs() > armedUntilMillis) {
            armedUntilMillis = 0L;
            tell("尚未确认或确认已过期。请先输入 /mapanim arm，或使用 U 打开设置面板后点击开始。", false);
            return;
        }
        armedUntilMillis = 0L;
        try {
            WorldSettings settings = MapAnimationClient.loadWorldSettings(MinecraftClient.getInstance());
            String start = parts.length >= 3 ? parts[2] : "";
            String end = parts.length >= 4 ? parts[3] : "";
            startWithSettings(start, end, settings);
        } catch (Exception e) {
            tell("无法读取当前世界设置：" + safeMessage(e), false);
        }
    }

    private boolean startWithSettings(String startText, String endText, WorldSettings settings) {
        if (state != State.IDLE || restoringInventory || pasteTaskCancellationPending) {
            String message = restoringInventory ? "正在恢复背包，请稍候再启动。"
                    : pasteTaskCancellationPending ? "正在停止前一次蓝图粘贴，请稍候再启动。" : "流程已经在运行。";
            tell(message, false);
            return false;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        try {
            config = RunConfiguration.fromSettings(client, settings);
            FrameCatalog.FrameRange available = config.frameCatalog.range();
            int first = parseFrame(startText, available.first(), "起始帧");
            int last = parseFrame(endText, available.last(), "结束帧");
            frames = config.frameCatalog.requireContiguousRange(first, last);
            List<String> problems = preflight(client);
            if (!problems.isEmpty()) {
                tell("无法启动：\n- " + String.join("\n- ", problems), false);
                resetRunState();
                return false;
            }

            int blockLimit = client.getServer().getGameRules().getInt(GameRules.COMMAND_MODIFICATION_BLOCK_LIMIT);
            clearCommands = buildClearCommands(config, blockLimit);
            frameIndex = 0;
            currentFrame = frames.getFirst();
            completedRangeText = frames.getFirst().stem() + "–" + frames.getLast().stem();
            clearCommandIndex = 0;
            mapIndex = 0;
            activeMap = null;
            stateTicks = 0;
            waitTicks = 0;
            commandPending = false;
            originalHudHidden = client.options.hudHidden;
            hudWasChanged = false;
            originalSelectedSlot = client.player.getInventory().selectedSlot;
            runServer = client.getServer();
            runId = UUID.randomUUID();
            state = State.TELEPORT_TO_INITIAL_CLEAR_CENTER;
            tell("已开始帧 " + completedRangeText + "；先移动到设置的蓝图加载中心并等待清场区域区块加载。"
                    + "每条 fill 按当前世界上限 " + blockLimit + " 自动分区。输入 /mapanim stop 或面板停止可中断后续动作。", false);
            return true;
        } catch (Exception e) {
            resetRunState();
            tell("无法启动：" + safeMessage(e), false);
            return false;
        }
    }

    private static int parseFrame(String text, int fallback, String label) throws IOException {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            int value = Integer.parseInt(text.trim());
            if (value < 0) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IOException(label + "必须是非负整数。", e);
        }
    }

    private List<String> preflight(MinecraftClient client) throws IOException {
        List<String> problems = new ArrayList<>();
        if (client.player == null || client.world == null || client.getServer() == null || !client.isInSingleplayer()) {
            problems.add("必须在单人世界中执行。");
            return problems;
        }
        if (!FabricLoader.getInstance().isModLoaded("litematica") || !FabricLoader.getInstance().isModLoaded("malilib")) {
            problems.add("当前实例未加载 Litematica 和 MaLiLib。");
        }
        if (!World.OVERWORLD.equals(client.world.getRegistryKey())) {
            problems.add("只能在主世界执行。");
        }
        if (!client.player.isCreative()) {
            problems.add("玩家必须处于创造模式。");
        }
        MinecraftServer server = client.getServer();
        ServerPlayerEntity serverPlayer = server.getPlayerManager().getPlayer(client.player.getUuid());
        if (serverPlayer == null || !serverPlayer.hasPermissionLevel(2)) {
            problems.add("当前玩家没有执行 fill 和 tp 所需的命令权限。");
        }
        int limit = server.getGameRules().getInt(GameRules.COMMAND_MODIFICATION_BLOCK_LIMIT);
        if (limit <= 0) {
            problems.add("当前世界 commandModificationBlockLimit 无效：" + limit);
        }
        if (DataManager.getRenderLayerRange().getLayerMode() != LayerMode.ALL) {
            problems.add("Litematica 当前图层模式不是 ALL，可能只粘贴部分高度。");
        }
        if (!Files.isDirectory(config.screenshotDirectory) || !Files.isWritable(config.screenshotDirectory)) {
            problems.add("screenshots 文件夹不可写：" + config.screenshotDirectory);
        }
        validateClearAreaRenderDistance(client, problems);
        validateFrames(problems);
        validateInventory(client, problems);

        TaskScheduler scheduler = TaskScheduler.getInstanceServer();
        synchronized (scheduler) {
            if (scheduler.hasTask(TaskPasteSchematicPerChunkDirect.class)) {
                problems.add("Litematica 已有直接粘贴任务运行中；请等待它完成后再启动。");
            }
        }
        return problems;
    }

    /**
     * The initial (and every later) clear is performed only after teleporting to
     * the configured load center and seeing every clear-area chunk client-side.
     * Catch an impossible render-distance configuration before mutating the
     * world, rather than waiting for the runtime chunk-load timeout.
     */
    private void validateClearAreaRenderDistance(MinecraftClient client, List<String> problems) {
        if (config == null || config.pasteLoadCenter == null) return;

        long centerChunkX = chunkForBlockCoordinate(config.pasteLoadCenter.x());
        long centerChunkZ = chunkForBlockCoordinate(config.pasteLoadCenter.z());
        long minChunkX = Math.floorDiv((long) config.clearMinX, 16L);
        long maxChunkX = Math.floorDiv((long) config.clearMaxX, 16L);
        long minChunkZ = Math.floorDiv((long) config.clearMinZ, 16L);
        long maxChunkZ = Math.floorDiv((long) config.clearMaxZ, 16L);

        long requiredRadius = Math.max(
                Math.max(Math.abs(minChunkX - centerChunkX), Math.abs(maxChunkX - centerChunkX)),
                Math.max(Math.abs(minChunkZ - centerChunkZ), Math.abs(maxChunkZ - centerChunkZ)));
        int availableRadius = client.options.getClampedViewDistance();
        if (requiredRadius > availableRadius) {
            problems.add("当前有效渲染距离为 " + availableRadius + " 区块；从蓝图加载中心到清场区域最远处需要 "
                    + requiredRadius + " 区块。请提高渲染距离，或调整清场范围/蓝图加载中心。");
        }
    }

    /** Converts a potentially negative block-space decimal coordinate to its chunk coordinate. */
    private static long chunkForBlockCoordinate(double coordinate) {
        return Math.floorDiv((long) Math.floor(coordinate), 16L);
    }

    private void validateFrames(List<String> problems) {
        for (FrameCatalog.FrameRef frame : frames) {
            if (!frame.file().getParent().equals(config.schematicDirectory)
                    || !Files.isRegularFile(frame.file())
                    || !Files.isReadable(frame.file())
                    || Files.isSymbolicLink(frame.file())) {
                problems.add("缺少可读蓝图：" + frame.file().getFileName());
                return;
            }
        }
    }

    private void validateInventory(MinecraftClient client, List<String> problems) {
        PlayerInventory inventory = client.player.getInventory();
        if (!inventory.getStack(0).isEmpty()) {
            problems.add("快捷栏 1 必须为空；它会在运行期间临时放置地图，不会与原物品交换。");
        }
        Set<Integer> sourceSlots = new HashSet<>();
        if (config.stickSourceSlot == 0) {
            problems.add("木棍来源格不能是快捷栏 1。");
        }
        sourceSlots.add(config.stickSourceSlot);
        if (!isStick(inventory.getStack(config.stickSourceSlot))) {
            problems.add("木棍来源格必须放置木棍。");
        }

        Set<Integer> mapIds = new HashSet<>();
        for (RunConfiguration.MapRefresh map : config.mapRefreshes) {
            if (map.sourceSlot() == 0) {
                problems.add("地图 " + (map.index() + 1) + " 的来源格不能是快捷栏 1。");
                continue;
            }
            if (!sourceSlots.add(map.sourceSlot())) {
                problems.add("地图 " + (map.index() + 1) + " 的来源格与其他地图或木棍重复。");
            }
            if (map.mapId() < 0) {
                problems.add("地图 " + (map.index() + 1) + " 的地图 ID 无效。");
            } else if (!isExpectedMap(inventory.getStack(map.sourceSlot()), map.mapId())) {
                problems.add("地图 " + (map.index() + 1) + "（" + map.sourceDisplayName()
                        + "）不是地图 ID " + map.mapId() + "。");
            }
            if (!mapIds.add(map.mapId())) {
                problems.add("地图 ID " + map.mapId() + " 被重复填写。");
            }
        }

        // The already-required empty hotbar slot 1 is also the temporary stick slot.
        // This deliberately avoids imposing a second, undocumented empty-hotbar requirement.
        toolRuntimeSlot = 0;
    }

    private void tickInternal(MinecraftClient client) {
        if (state == State.IDLE) {
            return;
        }
        if (runServer != null && client.getServer() != runServer) {
            abortForWorldChange(client.getServer());
            return;
        }
        if (client.player == null || client.world == null || client.getServer() == null || !client.isInSingleplayer()) {
            stop("世界已关闭或离开单人世界；自动流程停止。", true);
            return;
        }
        if (!World.OVERWORLD.equals(client.world.getRegistryKey())) {
            stop("已离开主世界；自动流程已停止并恢复背包。", true);
            return;
        }
        stateTicks++;
        try {
            switch (state) {
                case TELEPORT_TO_INITIAL_CLEAR_CENTER -> tickTeleportToInitialClearCenter();
                case WAIT_FOR_INITIAL_CLEAR_CHUNKS -> tickWaitForInitialClearChunks();
                case CLEARING -> tickClearing();
                case PREPARING_PASTE -> tickPreparingPaste();
                case TELEPORT_TO_PASTE_CENTER -> tickTeleportToPasteCenter();
                case WAIT_FOR_PASTE_CHUNKS -> tickWaitForPasteChunks();
                case PASTING -> tickPasting();
                case RESTORING_TOOL -> tickRestoringTool();
                case MOVING_MAP_TO_HOTBAR -> tickMovingMapToHotbar();
                case WAIT_AFTER_SELECTING_MAP -> tickWaitAfterSelectingMap();
                case TELEPORT_TO_MAP -> tickTeleportToMap();
                case WAIT_FOR_MAP_CHUNK -> tickWaitForMapChunk();
                case WAITING_FOR_MAP_REFRESH -> tickWaitingForMapRefresh();
                case RESTORING_MAP -> tickRestoringMap();
                case TELEPORT_TO_CAMERA -> tickTeleportToCamera();
                case WAITING_FOR_CAMERA -> tickWaitingForCamera();
                case HIDE_HUD_SETTLE -> tickHideHudSettle(client);
                case WAITING_FOR_SCREENSHOT -> tickWaitingForScreenshot(client);
                case IDLE -> { }
            }
        } catch (Exception e) {
            stop("流程发生错误：" + safeMessage(e), true);
        }
    }

    /**
     * The first clear must not start while its target chunks are outside the
     * client's loaded area.  In particular, a player who starts at the edge of
     * a map would otherwise observe the old terrain until they later visit it.
     * This command uses the same server-thread/token guard as every other tp.
     */
    private void tickTeleportToInitialClearCenter() {
        if (commandPending) return;
        RunConfiguration.PasteLoadCenter loadCenter = config == null ? null : config.pasteLoadCenter;
        if (loadCenter == null) {
            stop("未设置蓝图加载中心。请在“坐标选项”中填写 X、Y、Z。", true);
            return;
        }
        runServerCommand("tp @s " + decimal(loadCenter.x()) + " " + decimal(loadCenter.y()) + " " + decimal(loadCenter.z()), () -> {
            waitTicks = INITIAL_CLEAR_CHUNK_STABLE_TICKS;
            moveTo(State.WAIT_FOR_INITIAL_CLEAR_CHUNKS);
            tell("已到达蓝图加载中心；正在等待清场区域全部区块加载。", false);
        });
    }

    /**
     * Requires continuous coverage of the entire clear X/Z rectangle.  The Y
     * values do not change chunk loading, so they deliberately do not enter
     * this check.  If coverage drops again during the settle period, restart
     * that period rather than clearing against a partially refreshed client.
     */
    private void tickWaitForInitialClearChunks() {
        if (!areClearAreaChunksLoaded()) {
            waitTicks = INITIAL_CLEAR_CHUNK_STABLE_TICKS;
            if (stateTicks > CHUNK_LOAD_TIMEOUT_TICKS) {
                stop("清场区域区块加载超时。请提高渲染距离，使其覆盖整个清场区域，或缩小清场范围。", true);
            }
            return;
        }
        if (waitTicks-- > 0) return;
        tell("清场区域区块已加载并稳定，开始首帧清场。", false);
        moveTo(State.CLEARING);
    }

    private void tickClearing() {
        if (commandPending) return;
        if (clearCommandIndex >= clearCommands.size()) {
            tell("帧 " + currentFrame.stem() + " 清场完成；移动到设置的蓝图加载中心并等待区块加载。", false);
            moveTo(State.PREPARING_PASTE);
            return;
        }
        String command = clearCommands.get(clearCommandIndex);
        runServerCommand(command, () -> {
            clearCommandIndex++;
            if (clearCommandIndex == 1 || clearCommandIndex % 16 == 0 || clearCommandIndex == clearCommands.size()) {
                tell("帧 " + currentFrame.stem() + " 清场指令 " + clearCommandIndex + "/" + clearCommands.size(), false);
            }
        });
    }

    private void tickPreparingPaste() {
        if (commandPending) return;
        try {
            prepareCurrentSchematic();
        } catch (Exception e) {
            stop("无法读取蓝图 " + currentFrame.stem() + "：" + safeMessage(e), true);
            return;
        }
        toolMoved = true;
        runInventoryMutation("移动 Litematica 木棍", player -> {
            PlayerInventory inventory = player.getInventory();
            if (!isStick(inventory.getStack(config.stickSourceSlot))) {
                throw new IllegalStateException("木棍来源格已不再是木棍。");
            }
            if (!inventory.getStack(toolRuntimeSlot).isEmpty()) {
                throw new IllegalStateException("临时木棍格已被占用。");
            }
            ItemStack stick = inventory.getStack(config.stickSourceSlot);
            inventory.setStack(toolRuntimeSlot, stick);
            inventory.setStack(config.stickSourceSlot, ItemStack.EMPTY);
            selectServerHotbarSlot(player, toolRuntimeSlot);
        }, () -> moveTo(State.TELEPORT_TO_PASTE_CENTER));
    }

    private void prepareCurrentSchematic() throws IOException {
        Path path = currentFrame.file();
        if (!path.getParent().equals(config.schematicDirectory) || Files.isSymbolicLink(path)) {
            throw new IOException("蓝图路径校验失败。");
        }
        SchematicHolder holder = SchematicHolder.getInstance();
        Path normalized = path.toAbsolutePath().normalize();
        currentSchematicWasLoaded = holder.getAllSchematics().stream()
                .anyMatch(schematic -> schematic.getFile().toPath().toAbsolutePath().normalize().equals(normalized));
        currentSchematic = holder.getOrLoad(path.toFile());
        if (currentSchematic == null) {
            throw new IOException("Litematica 无法读取该文件。");
        }
        currentPlacement = SchematicPlacement.createFor(currentSchematic,
                new BlockPos(config.placementX, config.placementY, config.placementZ), currentFrame.stem(), true, true);
        // Do not use SchematicPlacement#getEclosingBox() here.  That value is
        // Litematica's optional rendered-outline cache and can legitimately be
        // null even for a valid .litematic.  The player supplies an explicit
        // chunk-loading position instead, which also keeps this workflow
        // independent from a schematic's sub-region/bounds representation.
        RunConfiguration.PasteLoadCenter loadCenter = config.pasteLoadCenter;
        if (loadCenter == null) {
            throw new IOException("未设置蓝图加载中心。请在“坐标选项”中填写 X、Y、Z。");
        }
        pasteCenterX = loadCenter.x();
        pasteCenterY = loadCenter.y();
        pasteCenterZ = loadCenter.z();
    }

    private void tickTeleportToPasteCenter() {
        if (commandPending) return;
        runServerCommand("tp @s " + decimal(pasteCenterX) + " " + decimal(pasteCenterY) + " " + decimal(pasteCenterZ), () -> {
            selectHotbarSlot(toolRuntimeSlot + 1);
            waitTicks = PASTE_LOAD_TICKS;
            moveTo(State.WAIT_FOR_PASTE_CHUNKS);
        });
    }

    private void tickWaitForPasteChunks() {
        if (!isClientChunkLoaded(pasteCenterX, pasteCenterZ)) {
            if (stateTicks > CHUNK_LOAD_TIMEOUT_TICKS) {
                stop("蓝图加载中心区块加载超时。请检查设置的加载中心是否靠近蓝图放置位置。", true);
            }
            return;
        }
        if (waitTicks-- > 0) return;
        beginPaste();
    }

    private void beginPaste() {
        if (currentPlacement == null || currentSchematic == null) {
            stop("蓝图放置状态丢失。", true);
            return;
        }
        SchematicPlacementManager manager = DataManager.getSchematicPlacementManager();
        TaskScheduler scheduler = TaskScheduler.getInstanceServer();
        synchronized (scheduler) {
            if (scheduler.hasTask(TaskPasteSchematicPerChunkDirect.class)) {
                stop("发现其他 Litematica 直接粘贴任务；为避免互相干扰而停止。", true);
                return;
            }
        }
        manager.addSchematicPlacement(currentPlacement, false);
        MinecraftClient client = MinecraftClient.getInstance();
        UUID expectedRun = runId;
        MinecraftServer expectedServer = client.getServer();
        UUID expectedPlayer = client.player == null ? null : client.player.getUuid();
        ownPasteTask = new TaskPasteSchematicPerChunkDirect(List.of(currentPlacement), DataManager.getRenderLayerRange(), true) {
            @Override
            public boolean execute(Profiler profiler) {
                // A task can already be scheduled when Stop is pressed. Returning true
                // prevents a later scheduler tick from changing the new/idle run's world.
                if (!Objects.equals(runId, expectedRun)) {
                    return true;
                }
                ServerPlayerEntity player = expectedServer == null || expectedPlayer == null
                        ? null : expectedServer.getPlayerManager().getPlayer(expectedPlayer);
                if (player == null || !World.OVERWORLD.equals(player.getWorld().getRegistryKey())) {
                    client.execute(() -> {
                        if (Objects.equals(runId, expectedRun) && state == State.PASTING) {
                            AutomationController.this.stop("已离开主世界；已取消蓝图粘贴。", true);
                        }
                    });
                    return true;
                }
                boolean complete = super.execute(profiler);
                if (complete) {
                    client.execute(() -> {
                        if (Objects.equals(runId, expectedRun) && state == State.PASTING) pasteTaskComplete = true;
                    });
                }
                return complete;
            }
        };
        pasteTaskComplete = false;
        scheduler.scheduleTask(ownPasteTask, Math.max(1, Configs.Generic.COMMAND_TASK_INTERVAL.getIntegerValue()));
        moveTo(State.PASTING);
        tell("已提交 Litematica 直接粘贴：" + currentFrame.file().getFileName(), false);
    }

    private void tickPasting() {
        if (pasteTaskComplete) {
            cleanupCurrentPlacement();
            ownPasteTask = null;
            moveTo(State.RESTORING_TOOL);
        } else if (stateTicks > 1_200) {
            stop("Litematica 粘贴等待超时。当前方块可能只粘贴了一部分。", true);
        }
    }

    private void tickRestoringTool() {
        if (commandPending) return;
        if (!toolMoved) {
            mapIndex = 0;
            moveTo(State.MOVING_MAP_TO_HOTBAR);
            return;
        }
        runInventoryMutation("放回 Litematica 木棍", player -> {
            PlayerInventory inventory = player.getInventory();
            if (!isStick(inventory.getStack(toolRuntimeSlot))) throw new IllegalStateException("临时木棍格内容已变化，无法安全恢复。");
            if (!inventory.getStack(config.stickSourceSlot).isEmpty()) throw new IllegalStateException("木棍来源格已被占用，无法安全恢复。");
            ItemStack stick = inventory.getStack(toolRuntimeSlot);
            inventory.setStack(config.stickSourceSlot, stick);
            inventory.setStack(toolRuntimeSlot, ItemStack.EMPTY);
        }, () -> {
            toolMoved = false;
            mapIndex = 0;
            moveTo(State.MOVING_MAP_TO_HOTBAR);
        });
    }

    private void tickMovingMapToHotbar() {
        if (commandPending) return;
        if (mapIndex >= config.mapRefreshes.size()) {
            moveTo(State.TELEPORT_TO_CAMERA);
            return;
        }
        RunConfiguration.MapRefresh map = config.mapRefreshes.get(mapIndex);
        activeMap = map;
        runInventoryMutation("移动地图到快捷栏 1", player -> {
            PlayerInventory inventory = player.getInventory();
            if (!inventory.getStack(0).isEmpty()) throw new IllegalStateException("快捷栏 1 在运行期间被占用。");
            if (!isExpectedMap(inventory.getStack(map.sourceSlot()), map.mapId())) {
                throw new IllegalStateException("地图来源格已不再是 ID " + map.mapId() + " 的地图。");
            }
            ItemStack stack = inventory.getStack(map.sourceSlot());
            inventory.setStack(0, stack);
            inventory.setStack(map.sourceSlot(), ItemStack.EMPTY);
            // Map updates are calculated by the integrated server. Selecting it here,
            // in the same server task as the move, prevents /tp from racing the client
            // UpdateSelectedSlotC2SPacket on a later tick.
            selectServerHotbarSlot(player, 0);
        }, () -> {
            selectHotbarSlot(1);
            waitTicks = 2;
            moveTo(State.WAIT_AFTER_SELECTING_MAP);
        });
    }

    private void tickWaitAfterSelectingMap() {
        if (waitTicks-- > 0) return;
        moveTo(State.TELEPORT_TO_MAP);
    }

    private void tickTeleportToMap() {
        if (commandPending) return;
        RunConfiguration.MapRefresh map = activeMap;
        if (map == null) {
            stop("当前地图状态丢失。", true);
            return;
        }
        runServerCommand("tp @s " + decimal(map.x()) + " " + decimal(map.y()) + " " + decimal(map.z()), () -> {
            moveTo(State.WAIT_FOR_MAP_CHUNK);
        });
    }

    private void tickWaitForMapChunk() {
        RunConfiguration.MapRefresh map = activeMap;
        if (map == null) {
            stop("当前地图状态丢失。", true);
            return;
        }
        if (!isClientChunkLoaded(map.x(), map.z())) {
            if (stateTicks > CHUNK_LOAD_TIMEOUT_TICKS) {
                stop("地图 " + map.mapId() + " 的刷新区块加载超时。", true);
            }
            return;
        }
        waitTicks = MAP_REFRESH_TICKS;
        moveTo(State.WAITING_FOR_MAP_REFRESH);
        tell("刷新地图 " + map.mapId() + "（" + (mapIndex + 1) + "/" + config.mapRefreshes.size() + "）。", false);
    }

    private void tickWaitingForMapRefresh() {
        if (waitTicks-- > 0) return;
        moveTo(State.RESTORING_MAP);
    }

    private void tickRestoringMap() {
        if (commandPending) return;
        RunConfiguration.MapRefresh map = activeMap;
        if (map == null) {
            stop("当前地图状态丢失。", true);
            return;
        }
        runInventoryMutation("放回地图", player -> {
            PlayerInventory inventory = player.getInventory();
            if (!isExpectedMap(inventory.getStack(0), map.mapId())) throw new IllegalStateException("快捷栏 1 中的地图已变化，无法安全恢复。");
            if (!inventory.getStack(map.sourceSlot()).isEmpty()) throw new IllegalStateException("地图来源格已被占用，无法安全恢复。");
            ItemStack stack = inventory.getStack(0);
            inventory.setStack(map.sourceSlot(), stack);
            inventory.setStack(0, ItemStack.EMPTY);
        }, () -> {
            activeMap = null;
            mapIndex++;
            moveTo(State.MOVING_MAP_TO_HOTBAR);
        });
    }

    private void tickTeleportToCamera() {
        if (commandPending) return;
        RunConfiguration.Camera camera = config.camera;
        runServerCommand("tp @s " + decimal(camera.x()) + " " + decimal(camera.y()) + " " + decimal(camera.z())
                + " " + decimal(camera.yaw()) + " " + decimal(camera.pitch()), () -> {
            waitTicks = CAMERA_SETTLE_TICKS;
            moveTo(State.WAITING_FOR_CAMERA);
            tell("已返回拍摄机位；等待画面稳定后截图。", false);
        });
    }

    private void tickWaitingForCamera() {
        if (waitTicks-- > 0) return;
        MinecraftClient client = MinecraftClient.getInstance();
        client.options.hudHidden = true;
        hudWasChanged = true;
        waitTicks = 2;
        moveTo(State.HIDE_HUD_SETTLE);
    }

    private void tickHideHudSettle(MinecraftClient client) {
        if (waitTicks-- > 0) return;
        takeScreenshot(client);
    }

    private void takeScreenshot(MinecraftClient client) {
        Path target = null;
        Path temporary = null;
        try {
            target = config.reserveNextScreenshotPath(currentFrame, RESERVED_SCREENSHOT_TARGETS);
            // ScreenshotRecorder overwrites an explicitly named target. Give it a
            // unique temporary file, then create the requested final name ourselves
            // without REPLACE_EXISTING once its async writer has finished.
            temporary = Files.createTempFile(config.screenshotDirectory, ".map-frame-runner-", ".png");
            pendingScreenshotPath = target;
            screenshotCallbackReceived = false;
            screenshotCallbackMessage = "";
            UUID expectedRun = runId;
            PendingScreenshot pending = new PendingScreenshot(expectedRun, target, temporary, config, currentFrame);
            ScreenshotRecorder.saveScreenshot(config.instanceRoot.toFile(), temporary.getFileName().toString(), client.getFramebuffer(),
                    message -> client.execute(() -> completeScreenshot(pending, message)));
            moveTo(State.WAITING_FOR_SCREENSHOT);
            tell("正在写入截图 " + target.getFileName() + "。", false);
        } catch (Exception e) {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // The file is inside screenshots and has a private temporary name.
                }
            }
            releaseScreenshotTarget(target);
            stop("截图失败：" + safeMessage(e), true);
        }
    }

    /** Handles the recorder's async result on the client thread, including after Stop. */
    private void completeScreenshot(PendingScreenshot pending, Text message) {
        boolean belongsToActiveRun = Objects.equals(runId, pending.runId())
                && state == State.WAITING_FOR_SCREENSHOT
                && Objects.equals(pendingScreenshotPath, pending.initialTarget());
        try {
            if (message.getContent() instanceof TranslatableTextContent translatable
                    && "screenshot.failure".equals(translatable.getKey())) {
                throw new IOException(message.getString());
            }
            Path finalTarget = moveTemporaryScreenshotWithoutOverwrite(pending);
            if (!belongsToActiveRun) {
                MapAnimationClient.LOGGER.info("Completed a screenshot that was already stopped: {}", finalTarget.getFileName());
                return;
            }
            pendingScreenshotPath = finalTarget;
            screenshotCallbackReceived = true;
            screenshotCallbackMessage = message.getString();
        } catch (Exception e) {
            if (belongsToActiveRun) {
                stop("截图写入失败：" + safeMessage(e), true);
            } else {
                MapAnimationClient.LOGGER.warn("Could not finalize a stopped run's screenshot", e);
            }
        } finally {
            try {
                Files.deleteIfExists(pending.temporary());
            } catch (IOException e) {
                MapAnimationClient.LOGGER.warn("Could not delete screenshot temporary file {}", pending.temporary(), e);
            }
            releaseScreenshotTarget(pending.currentTarget());
        }
    }

    /**
     * Copies with the default CREATE_NEW behavior rather than moving with replacement.
     * Thus a file created by another process after reservation gets a new suffix instead
     * of ever being overwritten.
     */
    private Path moveTemporaryScreenshotWithoutOverwrite(PendingScreenshot pending) throws IOException {
        for (int attempts = 0; attempts < Integer.MAX_VALUE; attempts++) {
            Path target = pending.currentTarget();
            try {
                Files.copy(pending.temporary(), target);
                return target;
            } catch (FileAlreadyExistsException collision) {
                releaseScreenshotTarget(target);
                pending.setCurrentTarget(pending.configuration().reserveNextScreenshotPath(pending.frame(), RESERVED_SCREENSHOT_TARGETS));
            }
        }
        throw new IOException("无法为截图选择未占用文件名。");
    }

    private static void releaseScreenshotTarget(Path target) {
        if (target == null) return;
        synchronized (RESERVED_SCREENSHOT_TARGETS) {
            RESERVED_SCREENSHOT_TARGETS.remove(target);
        }
    }

    private void tickWaitingForScreenshot(MinecraftClient client) {
        if (screenshotCallbackReceived) {
            try {
                if (!Files.isRegularFile(pendingScreenshotPath) || Files.size(pendingScreenshotPath) == 0L) {
                    stop("截图回调完成但目标 PNG 不存在或为空：" + pendingScreenshotPath.getFileName(), true);
                    return;
                }
            } catch (IOException e) {
                stop("无法校验截图文件：" + safeMessage(e), true);
                return;
            }
            tell("截图已保存：" + pendingScreenshotPath.getFileName(), false);
            restoreHud(client);
            frameIndex++;
            if (frameIndex >= frames.size()) finish(client);
            else {
                currentFrame = frames.get(frameIndex);
                clearCommandIndex = 0;
                mapIndex = 0;
                activeMap = null;
                // The player has just been at the camera. Return to the configured
                // load center for every frame so clear-area coverage is refreshed
                // before any subsequent /fill commands are issued.
                moveTo(State.TELEPORT_TO_INITIAL_CLEAR_CENTER);
            }
        } else if (stateTicks > SCREENSHOT_TIMEOUT_TICKS) {
            stop("等待截图写入超时。" + screenshotCallbackMessage, true);
        }
    }

    private void runServerCommand(String rawCommand, Runnable onSuccess) {
        if (commandPending) return;
        MinecraftClient client = MinecraftClient.getInstance();
        MinecraftServer server = client.getServer();
        if (server == null || client.player == null) {
            stop("集成服务器不可用。", true);
            return;
        }
        UUID expectedRun = runId;
        UUID playerId = client.player.getUuid();
        String command = rawCommand.startsWith("/") ? rawCommand.substring(1) : rawCommand;
        commandPending = true;
        server.execute(() -> {
            // Stop() replaces runId before scheduling inventory restoration. Check on
            // the server thread too, not only in the client callback, so stale fill/tp
            // requests cannot execute after a stop or a newly started run.
            if (!Objects.equals(runId, expectedRun)) return;
            try {
                ServerPlayerEntity player = server.getPlayerManager().getPlayer(playerId);
                if (player == null) throw new IllegalStateException("Integrated server 玩家实体不可用。");
                if (!World.OVERWORLD.equals(player.getWorld().getRegistryKey())) {
                    throw new IllegalStateException("玩家已离开主世界。");
                }
                ServerCommandSource source = server.getCommandSource().withEntity(player);
                server.getCommandManager().getDispatcher().execute(command, source);
                client.execute(() -> {
                    if (!Objects.equals(runId, expectedRun)) return;
                    commandPending = false;
                    onSuccess.run();
                });
            } catch (CommandSyntaxException | RuntimeException e) {
                boolean emptyFill = e instanceof CommandSyntaxException syntax && isExpectedEmptyFillFailure(command, syntax);
                client.execute(() -> {
                    if (!Objects.equals(runId, expectedRun)) return;
                    commandPending = false;
                    if (emptyFill) onSuccess.run();
                    else stop("命令失败（" + command + "）：" + safeMessage(e), true);
                });
            }
        });
    }

    private void runInventoryMutation(String description, Consumer<ServerPlayerEntity> mutation, Runnable onSuccess) {
        if (commandPending) return;
        MinecraftClient client = MinecraftClient.getInstance();
        MinecraftServer server = client.getServer();
        if (server == null || client.player == null) {
            stop("集成服务器不可用。", true);
            return;
        }
        UUID expectedRun = runId;
        UUID playerId = client.player.getUuid();
        commandPending = true;
        server.execute(() -> {
            // See runServerCommand(): queued inventory mutations must be cancelled at
            // their execution boundary, otherwise Stop could restore the old slot and
            // the stale mutation could move an item afterwards.
            if (!Objects.equals(runId, expectedRun)) return;
            try {
                ServerPlayerEntity player = server.getPlayerManager().getPlayer(playerId);
                if (player == null) throw new IllegalStateException("Integrated server 玩家实体不可用。");
                if (!World.OVERWORLD.equals(player.getWorld().getRegistryKey())) {
                    throw new IllegalStateException("玩家已离开主世界。");
                }
                mutation.accept(player);
                syncInventory(player);
                client.execute(() -> {
                    if (!Objects.equals(runId, expectedRun)) return;
                    commandPending = false;
                    onSuccess.run();
                });
            } catch (RuntimeException e) {
                client.execute(() -> {
                    if (!Objects.equals(runId, expectedRun)) return;
                    commandPending = false;
                    stop(description + "失败：" + safeMessage(e), true);
                });
            }
        });
    }

    private static void syncInventory(ServerPlayerEntity player) {
        player.getInventory().markDirty();
        player.playerScreenHandler.syncState();
        if (player.currentScreenHandler != player.playerScreenHandler) player.currentScreenHandler.syncState();
    }

    private static void selectServerHotbarSlot(ServerPlayerEntity player, int slot) {
        if (slot < 0 || slot >= PlayerInventory.getHotbarSize()) {
            throw new IllegalArgumentException("无效的快捷栏槽位：" + slot);
        }
        if (player.getInventory().selectedSlot != slot && player.getActiveHand() == Hand.MAIN_HAND) {
            player.clearActiveItem();
        }
        player.getInventory().setSelectedSlot(slot);
        player.updateLastActionTime();
        player.networkHandler.sendPacket(new UpdateSelectedSlotS2CPacket(slot));
    }

    private static boolean isExpectedEmptyFillFailure(String command, CommandSyntaxException exception) {
        if (!command.startsWith("fill ") || !command.endsWith(" air")) return false;
        return exception.getRawMessage() instanceof Text text
                && text.getContent() instanceof TranslatableTextContent translatable
                && "commands.fill.failed".equals(translatable.getKey());
    }

    private void selectHotbarSlot(int oneBasedSlot) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || oneBasedSlot < 1 || oneBasedSlot > PlayerInventory.getHotbarSize()) return;
        int selected = oneBasedSlot - 1;
        client.player.getInventory().selectedSlot = selected;
        client.player.networkHandler.sendPacket(new UpdateSelectedSlotC2SPacket(selected));
    }

    private void cleanupCurrentPlacement() {
        try {
            if (currentPlacement != null) {
                DataManager.getSchematicPlacementManager().removeSchematicPlacement(currentPlacement);
                currentPlacement = null;
            }
            if (currentSchematic != null) {
                if (!currentSchematicWasLoaded) SchematicHolder.getInstance().removeSchematic(currentSchematic);
                currentSchematic = null;
            }
            currentSchematicWasLoaded = false;
        } catch (Exception e) {
            MapAnimationClient.LOGGER.warn("Could not clean up temporary schematic placement", e);
        }
    }

    private void stop(String reason, boolean notify) {
        if (state == State.IDLE && !restoringInventory && !pasteTaskCancellationPending) {
            if (notify) tell(reason, false);
            return;
        }
        UUID oldRun = runId;
        MovedInventory moved = new MovedInventory(toolMoved, toolRuntimeSlot, config == null ? -1 : config.stickSourceSlot, activeMap, originalSelectedSlot);
        runId = null;
        commandPending = false;
        MinecraftClient client = MinecraftClient.getInstance();
        if (ownPasteTask != null && client.getServer() != null) {
            ITask task = ownPasteTask;
            pasteTaskCancellationPending = true;
            client.getServer().execute(() -> {
                try {
                    TaskScheduler.getInstanceServer().removeTask(task);
                } catch (RuntimeException e) {
                    MapAnimationClient.LOGGER.warn("Could not remove cancelled Litematica paste task", e);
                } finally {
                    client.execute(() -> pasteTaskCancellationPending = false);
                }
            });
        } else if (ownPasteTask != null) {
            // There is no remaining integrated server queue to drain (for example,
            // the world has just closed), so it cannot keep a later world blocked.
            pasteTaskCancellationPending = false;
        }
        cleanupCurrentPlacement();
        restoreHud(client);
        resetRunState();
        restoreMovedInventory(moved);
        if (notify) tell(reason, false);
        if (oldRun != null) MapAnimationClient.LOGGER.info("Automation run {} stopped: {}", oldRun, reason);
    }

    private void finish(MinecraftClient client) {
        cleanupCurrentPlacement();
        restoreHud(client);
        UUID completedRun = runId;
        String range = completedRangeText;
        int selectedSlot = originalSelectedSlot;
        resetRunState();
        pasteTaskCancellationPending = false;
        selectHotbarSlot(selectedSlot + 1);
        tell("全部完成：已处理帧 " + range + "。截图位于实例 screenshots 文件夹。", false);
        MapAnimationClient.LOGGER.info("Automation run {} completed", completedRun);
    }

    private void restoreMovedInventory(MovedInventory moved) {
        if (!moved.toolMoved() && moved.activeMap() == null) {
            selectHotbarSlot(moved.originalSelectedSlot() + 1);
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        MinecraftServer server = client.getServer();
        if (server == null || client.player == null) {
            tell("无法立即恢复背包；请重新进入该单人世界后检查快捷栏。", false);
            return;
        }
        restoringInventory = true;
        UUID playerId = client.player.getUuid();
        server.execute(() -> {
            List<String> problems = new ArrayList<>();
            try {
                ServerPlayerEntity player = server.getPlayerManager().getPlayer(playerId);
                if (player == null) throw new IllegalStateException("Integrated server 玩家实体不可用。");
                PlayerInventory inventory = player.getInventory();
                if (moved.activeMap() != null) {
                    RunConfiguration.MapRefresh map = moved.activeMap();
                    if (isExpectedMap(inventory.getStack(0), map.mapId()) && inventory.getStack(map.sourceSlot()).isEmpty()) {
                        ItemStack stack = inventory.getStack(0);
                        inventory.setStack(map.sourceSlot(), stack);
                        inventory.setStack(0, ItemStack.EMPTY);
                    } else if (!isExpectedMap(inventory.getStack(map.sourceSlot()), map.mapId())) {
                        problems.add("地图 ID " + map.mapId() + " 未能自动放回 " + map.sourceDisplayName());
                    }
                }
                if (moved.toolMoved() && moved.toolRuntimeSlot() >= 0 && moved.stickSourceSlot() >= 0) {
                    if (isStick(inventory.getStack(moved.toolRuntimeSlot())) && inventory.getStack(moved.stickSourceSlot()).isEmpty()) {
                        ItemStack stick = inventory.getStack(moved.toolRuntimeSlot());
                        inventory.setStack(moved.stickSourceSlot(), stick);
                        inventory.setStack(moved.toolRuntimeSlot(), ItemStack.EMPTY);
                    } else if (!isStick(inventory.getStack(moved.stickSourceSlot()))) {
                        problems.add("木棍未能自动放回来源格");
                    }
                }
                syncInventory(player);
            } catch (RuntimeException e) {
                problems.add("恢复背包失败：" + safeMessage(e));
            }
            client.execute(() -> {
                restoringInventory = false;
                if (client.getServer() != server) {
                    if (!problems.isEmpty()) {
                        MapAnimationClient.LOGGER.warn("Inventory restoration finished after a world change: {}", String.join("；", problems));
                    }
                    return;
                }
                selectHotbarSlot(moved.originalSelectedSlot() + 1);
                if (!problems.isEmpty()) tell(String.join("；", problems), false);
            });
        });
    }

    private void resetRunState() {
        state = State.IDLE;
        stateTicks = 0;
        waitTicks = 0;
        armedUntilMillis = 0L;
        config = null;
        runServer = null;
        frames = List.of();
        currentFrame = null;
        clearCommands = List.of();
        clearCommandIndex = 0;
        mapIndex = 0;
        activeMap = null;
        ownPasteTask = null;
        pasteTaskComplete = false;
        pendingScreenshotPath = null;
        screenshotCallbackReceived = false;
        screenshotCallbackMessage = "";
        toolMoved = false;
        toolRuntimeSlot = -1;
        runId = null;
    }

    private void reportStatus() {
        if (state == State.IDLE) {
            boolean armed = Util.getMeasuringTimeMs() <= armedUntilMillis;
            tell(restoringInventory ? "状态：正在恢复背包。" : armed ? "状态：已确认，等待 /mapanim start。" : "状态：空闲。", false);
            return;
        }
        String frame = currentFrame == null ? "?" : currentFrame.stem();
        tell("状态：" + state + "；当前帧 " + frame + "；清场指令 " + clearCommandIndex + "/" + clearCommands.size()
                + "；地图 " + Math.min(mapIndex + 1, config.mapRefreshes.size()) + "/" + config.mapRefreshes.size() + "。", false);
    }

    private void restoreHud(MinecraftClient client) {
        if (hudWasChanged && client != null) {
            client.options.hudHidden = originalHudHidden;
            hudWasChanged = false;
        }
    }

    private void moveTo(State next) {
        state = next;
        stateTicks = 0;
    }

    private void tell(String message, boolean overlay) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player != null) client.player.sendMessage(Text.literal("[地图画动画生成器] " + message), overlay);
        else MapAnimationClient.LOGGER.info(message);
    }

    private static List<String> buildClearCommands(RunConfiguration configuration, int blockLimit) {
        if (blockLimit <= 0) throw new IllegalArgumentException("当前 commandModificationBlockLimit 无效：" + blockLimit);
        long xSize = (long) configuration.clearMaxX - configuration.clearMinX + 1L;
        long ySize = (long) configuration.clearMaxY - configuration.clearMinY + 1L;
        long zSize = (long) configuration.clearMaxZ - configuration.clearMinZ + 1L;
        if (xSize <= 0 || ySize <= 0 || zSize <= 0) throw new IllegalArgumentException("清场区域无效。");

        long balancedX = Math.max(1L, (long) Math.sqrt(blockLimit * (xSize / (double) Math.max(1L, zSize))));
        long xChunk = Math.min(xSize, Math.min((long) blockLimit, balancedX));
        long zChunk = Math.min(zSize, Math.max(1L, blockLimit / xChunk));
        long area = Math.multiplyExact(xChunk, zChunk);
        long yChunk = Math.max(1L, blockLimit / area);
        long commandCount = Math.multiplyExact(
                Math.multiplyExact(ceilDiv(xSize, xChunk), ceilDiv(zSize, zChunk)),
                ceilDiv(ySize, yChunk));
        if (commandCount > MAX_CLEAR_COMMANDS) {
            throw new IllegalArgumentException("清场区域需要 " + commandCount + " 条 fill 指令，超过安全上限 "
                    + MAX_CLEAR_COMMANDS + "；请缩小清场坐标范围或提高 commandModificationBlockLimit。");
        }
        List<String> commands = new ArrayList<>();
        for (long x = configuration.clearMinX; x <= configuration.clearMaxX; x += xChunk) {
            long x2 = Math.min(configuration.clearMaxX, x + xChunk - 1L);
            for (long z = configuration.clearMinZ; z <= configuration.clearMaxZ; z += zChunk) {
                long z2 = Math.min(configuration.clearMaxZ, z + zChunk - 1L);
                for (long y = configuration.clearMinY; y <= configuration.clearMaxY; y += yChunk) {
                    long y2 = Math.min(configuration.clearMaxY, y + yChunk - 1L);
                    long volume = Math.multiplyExact(Math.multiplyExact(x2 - x + 1L, z2 - z + 1L), y2 - y + 1L);
                    if (volume > blockLimit) throw new IllegalArgumentException("分区生成超过 commandModificationBlockLimit：" + volume);
                    commands.add("fill " + x + " " + y + " " + z + " " + x2 + " " + y2 + " " + z2 + " air");
                }
            }
        }
        return List.copyOf(commands);
    }

    private static long ceilDiv(long dividend, long divisor) {
        return Math.floorDiv(dividend + divisor - 1L, divisor);
    }

    private static boolean isExpectedMap(ItemStack stack, int expectedId) {
        MapIdComponent mapId = stack.get(DataComponentTypes.MAP_ID);
        return stack.isOf(Items.FILLED_MAP) && mapId != null && mapId.id() == expectedId;
    }

    private static boolean isStick(ItemStack stack) {
        return stack.isOf(Items.STICK);
    }

    private static boolean isClientChunkLoaded(double x, double z) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null) return false;
        int blockX = (int) Math.floor(x);
        int blockZ = (int) Math.floor(z);
        return client.world.isChunkLoaded(blockX >> 4, blockZ >> 4);
    }

    /** Returns true only when every chunk touched by the configured clear X/Z box is client-loaded. */
    private boolean areClearAreaChunksLoaded() {
        if (config == null) return false;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.world == null) return false;

        long minChunkX = Math.floorDiv((long) config.clearMinX, 16L);
        long maxChunkX = Math.floorDiv((long) config.clearMaxX, 16L);
        long minChunkZ = Math.floorDiv((long) config.clearMinZ, 16L);
        long maxChunkZ = Math.floorDiv((long) config.clearMaxZ, 16L);
        for (long chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (long chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                if (!client.world.isChunkLoaded((int) chunkX, (int) chunkZ)) return false;
            }
        }
        return true;
    }

    private static String decimal(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("坐标必须是有限数字。");
        }
        // Keep the user-entered double precision without scientific notation; command
        // parsing accepts a normal decimal literal but coordinates such as 0.1234 must
        // not silently become 0.12.
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static String safeMessage(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message;
    }

    /** Per-writer state retained until Minecraft's asynchronous encoder calls back. */
    private static final class PendingScreenshot {
        private final UUID runId;
        private final Path initialTarget;
        private final Path temporary;
        private final RunConfiguration configuration;
        private final FrameCatalog.FrameRef frame;
        private Path currentTarget;

        private PendingScreenshot(UUID runId, Path target, Path temporary,
                                  RunConfiguration configuration, FrameCatalog.FrameRef frame) {
            this.runId = runId;
            this.initialTarget = target;
            this.currentTarget = target;
            this.temporary = temporary;
            this.configuration = configuration;
            this.frame = frame;
        }

        private UUID runId() { return runId; }
        private Path initialTarget() { return initialTarget; }
        private Path temporary() { return temporary; }
        private RunConfiguration configuration() { return configuration; }
        private FrameCatalog.FrameRef frame() { return frame; }
        private Path currentTarget() { return currentTarget; }
        private void setCurrentTarget(Path target) { currentTarget = target; }
    }

    private record MovedInventory(boolean toolMoved, int toolRuntimeSlot, int stickSourceSlot,
                                  RunConfiguration.MapRefresh activeMap, int originalSelectedSlot) {
    }
}

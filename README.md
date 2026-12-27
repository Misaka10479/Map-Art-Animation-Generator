# 地图画动画生成器

[English ↓](#map-art-animation-generator)

把一组按顺序编号的蓝图拍成连续的地图墙画面。每一帧，模组都会在指定区域清场、粘贴蓝图、逐张刷新地图，再回到固定机位隐藏 HUD，保存一张 PNG 截图。你可以将这些截图导入视频编辑器，按自己选择的帧率合成动画。

> [!WARNING]
> - 请先备份世界！每一帧都会清空指定区域，停止任务无法撤销已完成的修改。
> - 背包与快捷栏中的地图及木棍位置必须与 `U` 设置中的内容严格对应，否则任务不会启动。
> - 开始前请认真核对各个坐标，确保清场范围和蓝图实际占地不会损坏其他建筑。
> - 强烈建议使用独立的创造模式超平坦世界制作地图画动画。

> [!TIP]
> 推荐使用 [SlopeCraft](https://github.com/SlopeCraft/SlopeCraft) 将 PNG 图片序列批量转换为 `.litematic` 蓝图文件。

## 安装前置

- Minecraft Java Edition 1.21.2
- Java 21+
- Fabric Loader 0.19.3+
- [Litematica（投影）](https://modrinth.com/mod/litematica) 0.20.8+
- [MaLiLib](https://modrinth.com/mod/malilib) 0.22.8+

下载与 Minecraft 1.21.2 兼容的两个前置模组，与 `map-art-animation-generator-0.2.0-rc.4.jar` 一起放入游戏实例的 `mods` 文件夹。

仅支持单人世界的主世界创造模式，玩家需有执行 `fill` 和 `tp` 的权限。

## 地图画制作要求

### 1. 地图画尺寸

每张缩放等级为 0（1:1）的地图对应 128×128 格方块。

默认地图墙由 5×3 张地图组成，因此推荐使用 640×384 像素的图片序列。

| 地图排列 | 图片分辨率 | 地图数量 |
|---|---|---:|
| 1×1 | 128×128 | 1 |
| 2×1 | 256×128 | 2 |
| 3×2 | 384×256 | 6 |
| 4×3 | 512×384 | 12 |
| **5×3（默认）** | **640×384** | **15** |
| 6×4 | 768×512 | 24 |

自定义地图尺寸时，请遵循以下规则：

- 图片宽度 = 地图列数 × 128
- 图片高度 = 地图行数 × 128
- 所有帧应具有相同的画面尺寸、朝向和原点。
- 图片分辨率与最终截图分辨率相互独立。

### 2. 地图画朝向

从上方向下俯视，地图画应按照以下方向建造：

```text
                 北（-Z）
                    ↑
       ┌─────────────────────┐
       │                     │
西（-X）│       地图画        │ 东（+X）
       │                     │
       └─────────────────────┘
                    ↓
                 南（+Z）
```

- 图片上方朝北（−Z）。
- 图片下方朝南（+Z）。
- 图片左侧朝西（−X）。
- 图片右侧朝东（+X）。

模组按照蓝图原始方向进行粘贴，不会自动旋转或镜像蓝图。

### 3. 蓝图尺寸与边界

SlopeCraft 生成的蓝图可能包含额外的边缘辅助方块，因此蓝图实际尺寸可能大于图片分辨率。

以本项目使用的蓝图为例：

| 项目 | 尺寸 |
|---|---|
| 原始图片 | 640×384 像素 |
| 有效地图画区域 | 640×384 格 |
| 蓝图实际水平占地 | 642×386 格 |

蓝图高度还会受到图片内容及 SlopeCraft 转换设置的影响。

> [!IMPORTANT]
> 请确保蓝图没有超出世界建筑高度限制，并检查蓝图边缘是否超出清场范围。默认配置下，部分蓝图边缘位于清场区域之外。

## 默认坐标设置

模组内置了一套适用于 5×3 地图墙的默认配置。

| 设置项目 | 默认值 |
|---|---|
| 地图排列 | 5×3 |
| 蓝图粘贴原点 | (-65, -60, -65) |
| 蓝图加载中心 | (256, 0, 128) |
| 清场对角点 A | (575, -61, 319) |
| 清场对角点 B | (-64, 319, -65) |
| 摄影机坐标 | (256.5, 1, 384.5) |
| 水平视角 Yaw | -180° |
| 垂直视角 Pitch | 0° |
| 木棍位置 | 主背包第 1 行第 6 格 |

所有坐标均可在游戏内修改，设置将按照世界分别保存。

## 地图与展示墙准备

### 1. 地图创建

按照默认配置，需要准备 15 张地图。

- 使用缩放等级为 0 的地图。
- 不要锁定地图，否则地图内容无法正常刷新。
- 每张地图应覆盖对应的地图画区域。
- 将每张地图复制一份，一份放入展示框，另一份保留在背包中，用于自动刷新。
- 同一位置的展示地图和背包地图必须具有相同的地图 ID。

### 2. 地图编号与刷新坐标

默认地图编号按照蛇形排列。

下表中的数字代表地图 ID，默认刷新高度均为 Y=0。

| Z \ X | 0 | 128 | 256 | 384 | 512 |
|---|---|---|---|---|---|
| 0 | #0 | #1 | #2 | #3 | #4 |
| 128 | #9 | #8 | #7 | #6 | #5 |
| 256 | #10 | #11 | #12 | #13 | #14 |

如果世界中已经创建过其他地图，请根据实际地图 ID 修改设置，无需强制使用默认编号。

### 3. 展示墙朝向

默认摄影机位于地图画区域南侧，水平朝北拍摄。

因此，展示墙应位于摄影机北侧，展示框正面朝南，地图保持正向。

从摄影机视角观察，展示墙应按照以下方式排列：

```text
┌─────┬─────┬─────┬─────┬─────┐
│  0  │  1  │  2  │  3  │  4  │
├─────┼─────┼─────┼─────┼─────┤
│  9  │  8  │  7  │  6  │  5  │
├─────┼─────┼─────┼─────┼─────┤
│ 10  │ 11  │ 12  │ 13  │ 14  │
└─────┴─────┴─────┴─────┴─────┘
```

请根据实际游戏窗口比例及视场角（FOV）调整摄影机位置，确保完整的地图墙能够进入画面。

## 背包设置

默认背包布局如下：

| 背包位置 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 |
|---|---|---|---|---|---|---|---|---|---|
| 第一行 | #0 | #1 | #2 | #3 | #4 | 木棍 | — | — | — |
| 第二行 | #9 | #8 | #7 | #6 | #5 | — | — | — | — |
| 第三行 | #10 | #11 | #12 | #13 | #14 | — | — | — | — |
| 快捷栏 | **留空** | — | — | — | — | — | — | — | — |

`—` 表示没有特殊要求。

> [!IMPORTANT]
> 快捷栏第 1 格必须保持为空。模组会临时使用该位置切换木棍和地图，并在操作完成后将物品放回原来的位置。

## 开始使用

### 1. 准备蓝图文件

将按顺序编号的 `.litematic` 蓝图文件放入游戏实例的 `schematics` 文件夹。

```text
.minecraft/
└── schematics/
    ├── 001.litematic
    ├── 002.litematic
    ├── 003.litematic
    ├── 004.litematic
    └── ...
```

- 文件名必须为纯数字。
- 支持前导零。
- 所选帧范围内的编号必须连续。
- `1.litematic` 和 `001.litematic` 将被视为重复编号。

### 2. 启动任务

1. 进入单人创造模式世界。
2. 按 `U` 打开地图画动画生成器设置。
3. 在「坐标选项」中核对各个坐标及摄影机参数。
4. 在「地图选项」中核对地图尺寸、地图 ID、刷新点及背包位置。
5. 点击「扫描蓝图范围」。
6. 填写起始帧和结束帧。
7. 点击「开始」，确认清场范围后启动任务。

建议首次使用时先用 `001.litematic` 试拍，将起始帧和结束帧均设置为 `1`。

确认地图刷新、拼接方向和截图构图正常后，再开始批量生成。

### 3. 截图输出

截图会自动保存到游戏实例的 `screenshots` 文件夹。

```text
.minecraft/
└── screenshots/
    ├── 001.png
    ├── 002.png
    ├── 003.png
    ├── 004.png
    └── ...
```

截图文件名与对应蓝图编号一致。若存在同名文件，模组会自动添加序号，避免覆盖已有截图。

### 4. 停止任务

按 `U` →「停止」，或输入：

```mcfunction
/mapanim stop
```

## 其他注意事项

- 请确保渲染距离足以加载整个清场区域。
- 运行过程中请勿手动移动玩家、切换物品或修改背包布局。
- 运行过程中请勿切换世界或退出游戏。
- 建议在开始前固定游戏窗口尺寸、视场角及画面设置，避免不同帧之间出现画面变化。
- 模组负责蓝图粘贴、地图刷新和截图，视频拆帧、蓝图生成及最终视频合成需要使用其他工具完成。

## 开源许可

本项目采用 [LGPL-3.0-only](https://github.com/Misaka10479/Map-Art-Animation-Generator/blob/main/LICENSE) 开源许可证。

[GitHub 源码](https://github.com/Misaka10479/Map-Art-Animation-Generator) · [问题反馈](https://github.com/Misaka10479/Map-Art-Animation-Generator/issues)

---

# Map Art Animation Generator

[简体中文 ↑](#地图画动画生成器)

Turn a sequence of numbered schematics into screenshots of your map wall. For each frame, the mod clears the designated area, pastes the schematic, refreshes the maps one by one, then returns to a fixed camera position, hides the HUD and saves a PNG screenshot. Import the screenshots into a video editor to create an animation at your preferred frame rate.

> [!WARNING]
> - **Back up your world first!** The mod clears the designated area for every frame. Stopping a task cannot undo changes already made.
> - The maps and stick in your inventory and hotbar must be in the exact slots configured in the settings menu (press `U`). Otherwise, the task will not start.
> - Double-check all coordinates before starting. Keep other builds outside both the area to be cleared and the full footprint of the pasted schematic.
> - We strongly recommend using a dedicated Superflat world in Creative mode for map art animation.

> [!TIP]
> We recommend [SlopeCraft](https://github.com/SlopeCraft/SlopeCraft) for batch conversion of PNG image sequences into `.litematic` schematics.

## Requirements and installation

- Minecraft Java Edition 1.21.2
- Java 21+
- Fabric Loader 0.19.3+
- [Litematica](https://modrinth.com/mod/litematica) 0.20.8+
- [MaLiLib](https://modrinth.com/mod/malilib) 0.22.8+

Download versions of both dependencies compatible with Minecraft 1.21.2. Place them alongside `map-art-animation-generator-0.2.0-rc.4.jar` in your Minecraft instance’s `mods` folder.

The mod supports only singleplayer Creative mode in the Overworld. You need permission to run `fill` and `tp`.

## Preparing your map art

### 1. Image dimensions

Each map at zoom level 0 (1:1) covers 128×128 blocks.

The default map wall is five maps wide and three maps high. For this layout, use an image sequence at 640×384 pixels.

| Map layout | Image resolution (pixels) | Maps required |
|---|---|---:|
| 1×1 | 128×128 | 1 |
| 2×1 | 256×128 | 2 |
| 3×2 | 384×256 | 6 |
| 4×3 | 512×384 | 12 |
| **5×3 (default)** | **640×384** | **15** |
| 6×4 | 768×512 | 24 |

For a custom layout, follow these guidelines:

- Image width in pixels = number of map columns × 128
- Image height in pixels = number of map rows × 128
- Use the same dimensions, orientation and origin for every frame.
- The source image resolution and the final screenshot resolution are independent.

### 2. Orientation on the ground

Viewed from above, the map art should be oriented as follows:

```text
                 North (−Z)
                    ↑
         ┌─────────────────────┐
         │                     │
West (−X)│       Map art       │ East (+X)
         │                     │
         └─────────────────────┘
                    ↓
                 South (+Z)
```

- The top of the image points north (−Z).
- The bottom points south (+Z).
- The left edge faces west (−X).
- The right edge faces east (+X).

The mod pastes each schematic in its original orientation without automatically rotating or mirroring it.

### 3. Schematic dimensions and boundaries

SlopeCraft may add support blocks along the edges of a schematic, so its footprint can exceed the dimensions of the source image.

For example, the schematics used in this project have the following dimensions:

| Item | Dimensions |
|---|---|
| Source image | 640×384 pixels |
| Visible map art area | 640×384 blocks |
| Full schematic footprint | 642×386 blocks |

The schematic’s height also depends on the image content and the conversion settings in SlopeCraft.

> [!IMPORTANT]
> Make sure the entire schematic fits within the world’s build height limits. Check whether any edges extend beyond the area being cleared. With the default settings, parts of the example schematics extend outside this area.

## Default coordinates

The default configuration is designed for a 5×3 map wall.

| Setting | Default value |
|---|---|
| Map layout | 5×3 |
| Schematic paste origin | (-65, -60, -65) |
| Chunk loading center | (256, 0, 128) |
| Clear area corner A | (575, -61, 319) |
| Clear area corner B | (-64, 319, -65) |
| Camera position | (256.5, 1, 384.5) |
| Camera yaw | -180° |
| Camera pitch | 0° |
| Stick location | Main inventory, row 1, column 6 |

You can edit all coordinates in-game. Settings are saved separately for each world.

## Preparing the maps and display wall

### 1. Create your maps

The default layout requires 15 maps.

- Use maps at zoom level 0.
- Keep the maps unlocked so they can update.
- Each map should cover its corresponding section of the map art.
- Make a copy of each map. Put one in an item frame and keep the other in your inventory for automatic updates.
- Each displayed map and its inventory copy must share the same map ID.

### 2. Map IDs and refresh coordinates

The default map IDs follow a zigzag pattern, reversing direction on the middle row.

The cells below show the map IDs at each X and Z coordinate. The default refresh height is Y=0 for all maps.

| Z \ X | 0 | 128 | 256 | 384 | 512 |
|---|---|---|---|---|---|
| 0 | #0 | #1 | #2 | #3 | #4 |
| 128 | #9 | #8 | #7 | #6 | #5 |
| 256 | #10 | #11 | #12 | #13 | #14 |

If your world already contains other maps, enter your actual map IDs in settings. You do not need to use the default numbers.

### 3. Display wall orientation

The default camera sits south of the map art area and looks due north with a level view.

Build the display wall north of the camera, with the item frames facing south and the maps upright.

From the camera’s point of view, the map IDs should appear in this order:

```text
┌─────┬─────┬─────┬─────┬─────┐
│  0  │  1  │  2  │  3  │  4  │
├─────┼─────┼─────┼─────┼─────┤
│  9  │  8  │  7  │  6  │  5  │
├─────┼─────┼─────┼─────┼─────┤
│ 10  │ 11  │ 12  │ 13  │ 14  │
└─────┴─────┴─────┴─────┴─────┘
```

Adjust the camera position to fit the entire wall in the shot, taking your game window’s aspect ratio and field of view (FOV) into account.

## Inventory setup

Use the following inventory layout with the default settings:

| Inventory row | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 |
|---|---|---|---|---|---|---|---|---|---|
| Row 1 | #0 | #1 | #2 | #3 | #4 | Stick | — | — | — |
| Row 2 | #9 | #8 | #7 | #6 | #5 | — | — | — | — |
| Row 3 | #10 | #11 | #12 | #13 | #14 | — | — | — | — |
| Hotbar | **Empty** | — | — | — | — | — | — | — | — |

A dash (`—`) means the slot has no special requirements.

> [!IMPORTANT]
> Leave the first hotbar slot empty. The mod temporarily uses this slot to switch between the stick and the maps, then returns each item to its original slot.

## Getting started

### 1. Prepare the schematic files

Place your sequentially numbered `.litematic` files in the `schematics` folder of your Minecraft instance.

```text
.minecraft/
└── schematics/
    ├── 001.litematic
    ├── 002.litematic
    ├── 003.litematic
    ├── 004.litematic
    └── ...
```

- Use only digits before the file extension.
- Leading zeros are supported.
- Frame numbers must be consecutive throughout the selected range.
- `1.litematic` and `001.litematic` count as duplicate frame numbers.

### 2. Start a task

1. Enter a singleplayer world in Creative mode.
2. Press `U` to open Map Art Animation Generator settings.
3. Open **坐标选项** (Coordinates) and check all coordinates and camera settings.
4. Open **地图选项** (Maps) and check the grid dimensions, map IDs, refresh points and inventory slots.
5. Click **扫描蓝图范围** (Scan schematic range).
6. Enter the first and last frame numbers.
7. Click **开始** (Start). Check the area to be cleared, then confirm to begin.

For your first test, use `001.litematic` and set both frame numbers to `1`.

Before running the full sequence, check that the maps have updated, the tiles line up in the correct orientation and the screenshot is framed as intended.

### 3. Find your screenshots

Screenshots are saved automatically in your Minecraft instance’s `screenshots` folder.

```text
.minecraft/
└── screenshots/
    ├── 001.png
    ├── 002.png
    ├── 003.png
    ├── 004.png
    └── ...
```

Each screenshot uses the number of its corresponding schematic. If the filename is already taken, the mod adds a numbered suffix to preserve the existing screenshot.

### 4. Stop a task

Press `U` and select **停止** (Stop), or enter the following command:

```mcfunction
/mapanim stop
```

## Additional tips

- Set your render distance high enough to load the entire area to be cleared.
- While a task is running, avoid moving your character, switching items or rearranging your inventory.
- Stay in the same world and keep the game open until the task finishes.
- Set your window size, field of view and graphics settings before starting. Keep them unchanged for consistent framing and appearance across all frames.
- The mod handles schematic placement, map updates and screenshots. Use separate tools to extract frames from video, generate schematics and assemble the final video.

## License

This project is licensed under [LGPL-3.0-only](https://github.com/Misaka10479/Map-Art-Animation-Generator/blob/main/LICENSE).

[Source code](https://github.com/Misaka10479/Map-Art-Animation-Generator) · [Report an issue](https://github.com/Misaka10479/Map-Art-Animation-Generator/issues)

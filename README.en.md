# Map Art Animation Generator

[中文](README.md) · [Build guide](CONTRIBUTING.md) · [LGPL-3.0-only](LICENSE)

Automate map art animation in Minecraft Java Edition. For each numbered Litematica schematic, the mod clears the configured volume, pastes the build, refreshes the maps, moves to the camera and captures a PNG with the HUD hidden. The settings interface is in Chinese. Video conversion and encoding are outside the mod.

**Back up your world. Test in a disposable world first.** Each frame erases the entire box between the two corners, inclusive. The pasted build can extend outside it. Stopping cannot undo edits.

1. Use Minecraft 1.21.2, Java 21+, Fabric Loader 0.19.3+ and compatible builds of [Litematica](https://modrinth.com/mod/litematica) 0.20.8+ and [MaLiLib](https://modrinth.com/mod/malilib) 0.22.8+. Install all three mod JARs in the instance's `mods` folder.
2. Enter a singleplayer creative Overworld with permission to run fill and teleport commands. Place a map wall facing your camera. Keep matching maps and a stick in your inventory. Leave hotbar slot 1 empty.
3. Put `001.litematic` in `schematics`. For longer runs use consecutive numbers without duplicates. Press U. In 坐标选项 set both clear corners, paste origin, chunk loading center and camera. Never rely on the sample coordinates.
4. In 地图选项 enter the grid size, each map ID, inventory slot, refresh point and stick slot. Rows 1–3 are main inventory and row 4 is the hotbar.
5. Scan with 扫描蓝图范围. Set both endpoints to 1, select 开始, verify the corners, then confirm. Inspect `screenshots/001.png` before processing a longer sequence. Existing files receive a suffix.

Use `/mapanim status` or `/mapanim stop`. The command path uses `/mapanim arm` followed within 30 seconds by `/mapanim start 1 1` and skips the graphical prompt. Settings are saved in the world's `data/map-frame-runner.json`. Avoid switching worlds during a run.


## 5×3

Worlds without saved settings use the 5×3 layout below. Existing settings are preserved.

| Setting / 设置 | XYZ |
|---|---|
| Origin / 蓝图原点 | -65, -60, -65 |
| Load center / 加载中心 | 256, 0, 128 |
| Clear A / 清场 A | 575, -61, 319 |
| Clear B / 清场 B | -64, 319, -65 |
| Camera / 机位 | 256.5, 1, 384.5 (yaw -180°, pitch 0°) |

| Z / 背包行 Inventory row | X=0 | 128 | 256 | 384 | 512 |
|---|---|---|---|---|---|
| 0 / 1 | 0 | 1 | 2 | 3 | 4 |
| 128 / 2 | 9 | 8 | 7 | 6 | 5 |
| 256 / 3 | 10 | 11 | 12 | 13 | 14 |

Map IDs / 地图 ID · Y=0 · Stick / 木棍 R1 C6

// SPDX-License-Identifier: LGPL-3.0-only
package com.mystikus.mapanimation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A live scan of pure-numeric {@code .litematic} files in the instance schematics directory. */
public final class FrameCatalog {
    private static final Pattern FILE_NAME = Pattern.compile("^(\\d+)\\.litematic$");

    private final Path directory;
    private final TreeMap<Integer, FrameRef> frames;

    private FrameCatalog(Path directory, TreeMap<Integer, FrameRef> frames) {
        this.directory = directory;
        this.frames = frames;
    }

    public static FrameCatalog scan(Path schematicDirectory) throws IOException {
        Path directory = schematicDirectory.toAbsolutePath().normalize();
        if (!Files.isDirectory(directory)) {
            throw new IOException("找不到蓝图目录：" + directory);
        }
        TreeMap<Integer, FrameRef> frames = new TreeMap<>();
        try (var entries = Files.list(directory)) {
            var iterator = entries.iterator();
            while (iterator.hasNext()) {
                Path candidate = iterator.next();
                if (!Files.isRegularFile(candidate) || Files.isSymbolicLink(candidate)) {
                    continue;
                }
                String name = candidate.getFileName().toString();
                Matcher matcher = FILE_NAME.matcher(name);
                if (!matcher.matches()) {
                    continue;
                }
                String stem = matcher.group(1);
                int number;
                try {
                    number = Integer.parseInt(stem);
                } catch (NumberFormatException ignored) {
                    throw new IOException("蓝图编号超出整数范围：" + name);
                }
                FrameRef ref = new FrameRef(number, stem, candidate.toAbsolutePath().normalize());
                FrameRef previous = frames.putIfAbsent(number, ref);
                if (previous != null) {
                    throw new IOException("蓝图编号重复：" + previous.file().getFileName() + " 与 " + name);
                }
            }
        }
        if (frames.isEmpty()) {
            throw new IOException("schematics 文件夹中没有纯数字命名的 .litematic 蓝图。");
        }
        return new FrameCatalog(directory, frames);
    }

    public FrameRange range() {
        return new FrameRange(frames.firstKey(), frames.lastKey());
    }

    public FrameRef frame(int number) {
        return frames.get(number);
    }

    /** Returns every requested frame, rejecting holes before any world change happens. */
    public List<FrameRef> requireContiguousRange(int first, int last) throws IOException {
        if (first > last) {
            throw new IOException("起始帧不能大于结束帧。");
        }
        List<FrameRef> result = new ArrayList<>();
        for (int number = first; number <= last; number++) {
            FrameRef ref = frames.get(number);
            if (ref == null) {
                throw new IOException("缺少蓝图：" + number + ".litematic");
            }
            result.add(ref);
            if (number == Integer.MAX_VALUE) {
                break;
            }
        }
        return List.copyOf(result);
    }

    public Path directory() {
        return directory;
    }

    public Map<Integer, FrameRef> frames() {
        return Map.copyOf(frames);
    }

    public record FrameRef(int number, String stem, Path file) {
    }

    public record FrameRange(int first, int last) {
    }
}

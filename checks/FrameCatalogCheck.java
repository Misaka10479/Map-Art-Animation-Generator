// SPDX-License-Identifier: LGPL-3.0-only
import com.mystikus.mapanimation.FrameCatalog;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class FrameCatalogCheck {
    interface Operation { void run() throws IOException; }

    static void expectFailure(Operation operation) throws IOException {
        try {
            operation.run();
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("Invalid input accepted");
    }

    public static void main(String[] args) throws IOException {
        Path dir = Files.createTempDirectory(Path.of(args[0]), "frames-");
        Files.createFile(dir.resolve("other.litematic"));
        expectFailure(() -> FrameCatalog.scan(dir));
        Files.createFile(dir.resolve("001.litematic"));
        Files.createFile(dir.resolve("3.litematic"));
        var catalog = FrameCatalog.scan(dir);
        if (catalog.range().first() != 1 || catalog.range().last() != 3) throw new AssertionError();
        expectFailure(() -> catalog.requireContiguousRange(1, 3));
        expectFailure(() -> catalog.requireContiguousRange(3, 1));
        Files.createFile(dir.resolve("2.litematic"));
        var frames = FrameCatalog.scan(dir).requireContiguousRange(1, 3);
        if (frames.size() != 3 || !frames.getFirst().stem().equals("001")) throw new AssertionError();
        Files.createFile(dir.resolve("1.litematic"));
        expectFailure(() -> FrameCatalog.scan(dir));
        System.out.println("Frame catalog checks passed");
    }
}

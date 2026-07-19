package ru.vk.itmo.solution;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public record SSTable(
        MemorySegment page,
        Path path,
        int number
) {
    public static SSTable fromPathAndArena(Path path, Arena arena) throws IOException {
        int number = Integer.parseInt(path.getFileName().toString().substring(Utils.SS_TABLE_PREFIX.length()));
        try (FileChannel fileChannel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            return new SSTable(
                    fileChannel.map(FileChannel.MapMode.READ_WRITE, 0, Files.size(path), arena),
                    path,
                    number
            );
        }
    }

    public void delete() throws IOException {
        Files.deleteIfExists(path);
    }

    public SSTable toMoved(Path dir) {
        return new SSTable(page, Utils.getSSTablePath(dir, 1), 1);
    }
}

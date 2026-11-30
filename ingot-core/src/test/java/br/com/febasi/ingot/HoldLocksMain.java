package br.com.febasi.ingot;

import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * A separate process for {@link ParallelResolutionTest}: takes an exclusive lock on every file
 * named in {@code args}, prints {@code locked}, and holds them until its stdin is closed.
 */
public final class HoldLocksMain {
    private HoldLocksMain() {}

    public static void main(String[] args) throws Exception {
        List<FileLock> locks = new ArrayList<>();
        for (String a : args) {
            locks.add(FileChannel.open(Path.of(a), StandardOpenOption.WRITE).lock());
        }
        System.out.println("locked");
        System.out.flush();
        while (System.in.read() >= 0) {
            // Hold until the parent closes stdin.
        }
        for (FileLock l : locks) {
            l.release();
        }
    }
}

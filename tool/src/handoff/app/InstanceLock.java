package handoff.app;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Ensures only one Play window runs per computer (an OS file lock, released automatically on exit). */
public final class InstanceLock {
    private static FileChannel channel;
    private static FileLock lock;

    private InstanceLock() {}

    public static synchronized boolean acquire(Path stateDir) {
        try {
            Files.createDirectories(stateDir);
            channel = FileChannel.open(stateDir.resolve("tool.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            lock = channel.tryLock();
            return lock != null;
        } catch (IOException | java.nio.channels.OverlappingFileLockException e) {
            return false;
        }
    }
}

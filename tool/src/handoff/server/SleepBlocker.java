package handoff.server;

import handoff.util.Log;
import handoff.util.Os;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.concurrent.CountDownLatch;

/**
 * Keeps the computer from idle-sleeping while hosting.
 * Windows: SetThreadExecutionState via FFM from one long-lived thread. macOS: caffeinate -i -w &lt;pid&gt;.
 * Note: nothing can stop a MacBook from sleeping when its lid is closed (handled by self-fencing).
 */
public abstract class SleepBlocker implements AutoCloseable {

    public static SleepBlocker start(long serverPid, Log log) {
        try {
            if (Os.isWindows()) return new WindowsBlocker(log);
            if (Os.isMac()) return new MacBlocker(serverPid, log);
        } catch (Throwable t) {
            log.warn("could not prevent sleep: " + t);
        }
        return new SleepBlocker() { @Override public void close() { } };
    }

    @Override public abstract void close();

    private static final class WindowsBlocker extends SleepBlocker {
        private static final int ES_CONTINUOUS = 0x80000000;
        private static final int ES_SYSTEM_REQUIRED = 0x00000001;
        private final CountDownLatch release = new CountDownLatch(1);
        private final Thread thread;

        WindowsBlocker(Log log) {
            thread = new Thread(() -> {
                try {
                    MethodHandle set = Linker.nativeLinker().downcallHandle(
                            SymbolLookup.libraryLookup("kernel32", Arena.global())
                                    .find("SetThreadExecutionState").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
                    int prev = (int) set.invokeExact(ES_CONTINUOUS | ES_SYSTEM_REQUIRED);
                    if (prev == 0) log.warn("SetThreadExecutionState failed");
                    else log.info("sleep prevented while hosting");
                    release.await();
                    int ignored = (int) set.invokeExact(ES_CONTINUOUS);
                } catch (Throwable t) {
                    log.warn("could not prevent sleep: " + t);
                }
            }, "sleep-blocker");
            thread.setDaemon(true);
            thread.start();
        }

        @Override public void close() { release.countDown(); }
    }

    private static final class MacBlocker extends SleepBlocker {
        private final Process caffeinate;

        MacBlocker(long pid, Log log) throws java.io.IOException {
            caffeinate = new ProcessBuilder("/usr/bin/caffeinate", "-i", "-w", Long.toString(pid))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            log.info("caffeinate started (idle sleep prevented while the server runs)");
        }

        @Override public void close() { caffeinate.destroy(); }
    }
}

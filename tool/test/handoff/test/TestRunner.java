package handoff.test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Runs every {@link Test} method of the listed classes. Optional argument: a substring filter on
 * "Class.method". Exit code 1 if anything failed.
 */
public final class TestRunner {
    private static final List<Class<?>> CLASSES = List.of(
            UnitTests.class,
            ModsTests.class,
            SettingsTests.class,
            RepoTests.class,
            LockProtocolTests.class,
            ServerTests.class,
            AdminTests.class,
            HistoryTests.class,
            ControllerTests.class);

    public static void main(String[] args) {
        String filter = args.length > 0 ? args[0] : "";
        int passed = 0;
        List<String> failed = new ArrayList<>();
        long t0 = System.nanoTime();
        for (Class<?> c : CLASSES) {
            Method[] methods = c.getDeclaredMethods();
            Arrays.sort(methods, Comparator.comparing(Method::getName));
            for (Method m : methods) {
                if (!m.isAnnotationPresent(Test.class)) continue;
                String name = c.getSimpleName() + "." + m.getName();
                if (!name.contains(filter)) continue;
                long s = System.nanoTime();
                try {
                    Object inst = c.getDeclaredConstructor().newInstance();
                    m.invoke(inst);
                    passed++;
                    System.out.printf("  PASS  %-60s %6d ms%n", name, (System.nanoTime() - s) / 1_000_000);
                } catch (InvocationTargetException e) {
                    failed.add(name);
                    System.out.printf("  FAIL  %-60s %6d ms%n", name, (System.nanoTime() - s) / 1_000_000);
                    e.getCause().printStackTrace(System.out);
                } catch (ReflectiveOperationException e) {
                    failed.add(name);
                    System.out.println("  ERROR " + name + ": " + e);
                }
            }
        }
        System.out.printf("%n%d passed, %d failed (%.1f s)%n", passed, failed.size(), (System.nanoTime() - t0) / 1e9);
        if (!failed.isEmpty()) {
            System.out.println("Failed: " + failed);
            System.exit(1);
        }
        System.exit(0);
    }
}

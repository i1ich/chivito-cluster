package uy.chivito.kitchen;

import java.lang.management.ManagementFactory;
import java.time.Duration;

/** Cooking is CPU work, so the HPA in Evening 3 has something to measure. */
final class Grill {

    private static final java.lang.management.ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();

    private Grill() {}

    static void cook(Duration cpu) {
        long target = THREADS.getCurrentThreadCpuTime() + cpu.toNanos();
        double sink = 0;
        while (THREADS.getCurrentThreadCpuTime() < target) {
            for (int i = 1; i < 10_000; i++) {
                sink += Math.sqrt(i) * Math.sin(i);
            }
        }
        if (sink == 42) {
            System.out.println("unlikely"); // keeps the JIT from removing the loop
        }
    }
}

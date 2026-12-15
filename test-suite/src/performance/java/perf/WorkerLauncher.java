/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
 * Copyright 2017 Samuel Michaelis. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * If you use this software for scientific research then please cite the following publication(s):
 *
 * M. Hoffer, C. Poliwoda, & G. Wittum. (2013). Visual reflection library:
 * a framework for declarative GUI programming on the Java platform.
 * Computing and Visualization in Science, 2013, 16(4),
 * 181–192. http://dx.doi.org/10.1007/s00791-014-0230-y
 */
package perf;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Optional placement and preflight checks apply only to worker processes. */
final class WorkerLauncher {
    private static final long FORK_TIMEOUT_MINUTES = 5;
    static final String WORKER_CPUS = System.getProperty("vmf.performance.cpus");
    private static final String MAX_CPU_PERCENT = System.getProperty("vmf.performance.maxCpuPercent");

    private WorkerLauncher() { }

    static void describe(ObjectNode report) {
        if (WORKER_CPUS != null) report.put("worker_cpus", WORKER_CPUS);
        if (MAX_CPU_PERCENT != null) report.put("max_start_cpu_percent", cpuLimit());
    }

    private static int cpuLimit() {
        int percent = Integer.parseInt(MAX_CPU_PERCENT);
        if (percent < 1 || percent > 100) throw new IllegalArgumentException("Expected -PperformanceMaxCpuPercent=1..100");
        return percent;
    }

    // Sample before launch, never during a timed batch. Do not retry or discard a completed fork.
    static void awaitQuietHost() throws InterruptedException {
        if (MAX_CPU_PERCENT == null) return;
        int limit = cpuLimit();
        var os = ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class);
        if (os == null) throw new IllegalStateException("Host CPU load is unavailable");
        os.getSystemCpuLoad(); // Prime the interval counter.
        int quiet = 0;
        for (int seconds = 1; seconds <= 60; seconds++) {
            Thread.sleep(1000);
            double load = os.getSystemCpuLoad() * 100;
            if (!(load >= 0 && load <= 100)) throw new IllegalStateException("Host CPU load is unavailable");
            quiet = load <= limit ? quiet + 1 : 0;
            if (quiet == 3) {
                System.out.printf(Locale.ROOT, "Host CPU %.1f%% after %d s, starting worker%n", load, seconds);
                return;
            }
            if (seconds % 10 == 0) {
                System.out.printf(Locale.ROOT, "Waiting for host CPU <= %d%%, sampled %.1f%%%n", limit, load);
            }
        }
        throw new IllegalStateException("Host remained busy. Performance run incomplete, no qualification.");
    }

    private static ProcessBuilder workerProcess(List<String> command) throws Exception {
        var builder = new ProcessBuilder(command);
        if (WORKER_CPUS == null) return builder;
        if (!WORKER_CPUS.matches("[0-9]+(,[0-9]+)*")) {
            throw new IllegalArgumentException("Expected a comma-separated list of logical CPU numbers");
        }
        String os = System.getProperty("os.name");
        if (os.startsWith("Windows")) {
            // Pass an argument array as data. Windows PowerShell parses JVM flags such as -XX: as named arguments.
            builder.environment().put("VMF_WORKER_ARGS", new ObjectMapper().writeValueAsString(command));
            return builder.command("powershell.exe", "-NoProfile", "-NonInteractive", "-File",
                    System.getProperty("vmf.performance.windowsLauncher"), WORKER_CPUS);
        }
        if (os.equals("Linux")) {
            var args = new ArrayList<>(List.of("taskset", "--cpu-list", WORKER_CPUS));
            args.addAll(command);
            return builder.command(args);
        }
        throw new IllegalStateException("Worker CPU selection is unsupported on " + os);
    }

    static void execute(List<String> command, String process, String step) throws Exception {
        var worker = workerProcess(command).inheritIO().start();
        try {
            if (!worker.waitFor(FORK_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                throw new IllegalStateException(process + " timed out in " + step);
            }
            if (worker.exitValue() != 0) {
                throw new IllegalStateException(process + " failed in " + step);
            }
        } finally {
            if (worker.isAlive()) {
                worker.descendants().forEach(ProcessHandle::destroyForcibly);
                worker.destroyForcibly();
            }
        }
    }
}

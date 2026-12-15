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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Exercise the real decision and reporting path with synthetic data. Never time a CI host. */
public final class PerformanceGateCheck {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> order = new ArrayList<>();

    private PerformanceGateCheck() { }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory(Files.createDirectories(Path.of(args[0])), "check-");
        Path baseline = dir.resolve("fixture.json");
        var reference = new Fixture("control", 100, 100, 100);
        PerformanceGate.run("baseline", reference, baseline, dir.resolve("reference.json"), null);
        var original = PerformanceInputs.sha256(baseline);

        // One outlier is harmless. The exact upper limit is inclusive.
        var limit = new Fixture("candidate", 125, 125, 200);
        verify(baseline, limit, reference, "passed");
        var limits = JSON.readTree(limit.run.resolve("candidate.json").toFile()).path("measurements");
        require(limits.path("edit").path("limit").asDouble() == 125, "Changed minimum relative noise");
        require(limits.path("floor").path("limit").asDouble() == 3.5, "Changed absolute noise floor");
        require(limits.path("spread").path("limit").asDouble() == 130, "Changed fork deviation multiplier");
        require(limits.path("cap").path("limit").asDouble() == 150, "Changed maximum relative noise");
        var slow = new Fixture("candidate", 140, 160, 110);
        var result = verify(baseline, slow, reference, "candidate_failed");
        require(result.path("candidate_only_failed").get(0).asText().equals("edit"), "Candidate regression lost");

        var noisy = new Fixture("control", 200, 150, 100);
        result = verify(baseline, limit, noisy, "control_failed");
        require(result.path("control_only_failed").get(0).asText().equals("edit"), "Bad control accepted");
        result = verify(baseline, slow, noisy, "control_failed");
        require(result.path("both_failed").get(0).asText().equals("edit"), "Shared failure lost");
        var edit = result.path("measurements").path("edit");
        require(edit.path("candidate_slower_pairs").asInt() == 2, "Unpaired timing comparison");
        require(edit.path("candidate_end_to_start").get(0).asDouble() == 0.5, "Lost within-fork drift");
        require(edit.path("paired_ratios").get(0).asDouble() == 0.7
                && edit.path("median_ratio").asDouble() == 160.0 / 150, "Pair order or median incorrect");
        require(original.equals(PerformanceInputs.sha256(baseline)), "Checking a candidate changed its baseline");
        try (var files = Files.list(dir)) {
            require(files.filter(path -> Files.exists(path.resolve("comparison.json"))).count() == 4,
                    "An older paired report was overwritten");
        }
        var changed = new Fixture("rebuilding", 90, 90, 90) {
            public String fingerprint() { return order.isEmpty() ? "before" : "after"; }
        };
        order.clear();
        try {
            PerformanceGate.run("test", changed, baseline, dir.resolve("candidate.json"), reference);
            throw new AssertionError("A rebuild during the run should invalidate the result");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().contains("inputs changed"), "Unexpected rejection of changed inputs");
            require(!Files.exists(reference.run.resolve("comparison.json")), "Published an invalid result");
            require(Files.exists(reference.run.resolve("test-forks/fork-3.json")), "Lost rejected samples");
        }
        PerformanceGate.run("observer-report", slow, baseline, dir.resolve("candidate.json"), reference);
        var diagnostic = JSON.readTree(slow.run.resolve("comparison.json").toFile());
        require("diagnostic".equals(diagnostic.path("status").asText()), "Uncalibrated run counted as a pass");
        System.out.println("Verified paired gate, fork order, limits, failure exits, inputs and retained reports.");
    }

    private static JsonNode verify(Path baseline, Fixture candidate, Fixture control, String status) throws Exception {
        order.clear();
        boolean failed = false;
        try {
            PerformanceGate.run("test", candidate, baseline, baseline.resolveSibling("candidate.json"), control);
        } catch (IllegalStateException ex) {
            failed = true;
        }
        require(failed != status.equals("passed"), "Incorrect exit for " + status);
        require(order.equals(List.of("control0", "candidate0", "candidate1", "control1", "control2", "candidate2")),
                "Forks must be paired and alternate the first build");
        var report = JSON.readTree(candidate.run.resolve("comparison.json").toFile());
        require(report.path("status").asText().equals(status), "Incorrect qualification result");
        return report;
    }

    private static class Fixture implements PerformanceGate.Lane {
        private final String name;
        private final double[] medians;
        private Path run;

        Fixture(String name, double... medians) {
            this.name = name;
            this.medians = medians;
        }

        public Map<String, Integer> workloads() { return Map.of("edit", 1, "floor", 1, "spread", 1, "cap", 1); }
        public void describe(ObjectNode environment) { environment.put("lane", "fixture"); }
        public String location() { return name; }
        public String fingerprint() { return name; }

        public JsonNode measure(int fork, Path output) throws Exception {
            order.add(name + fork);
            run = output.getParent().getParent();
            var node = JSON.createObjectNode();
            addCase(node, "edit", medians[fork]);
            addCase(node, "floor", 1);
            addCase(node, "spread", 90 + 10 * fork);
            addCase(node, "cap", 50 + 50 * fork);
            JSON.writeValue(output.toFile(), node);
            return node;
        }

        private static void addCase(ObjectNode node, String name, double value) {
            var samples = node.putObject(name).put("median", value).put("p95", 2 * value)
                    .put("p99", 2 * value).putArray("samples_ns_per_op");
            for (int i = 0; i < 128; i++) samples.add(i < 32 ? 2 * value : value);
        }
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}

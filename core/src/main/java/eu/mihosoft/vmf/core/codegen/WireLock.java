/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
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
 * 181–192. http://doi.org/10.1007/s00791-014-0230-y
 */
package eu.mihosoft.vmf.core.codegen;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

/** Stable assignments per package, concrete message and enum. Only an explicit update writes the file. */
public final class WireLock {
    public static final String FILE = "vmf-wire.lock";
    public static final String UPDATE = "Run vmfUpdateWireLock or GenerateModel --update-wire-lock";
    private static final String HEADER = "vmf-wire-lock 1\nmodel ";
    private static final int MAX = 536870911;

    public enum Change { VERIFY, UPDATE, ALLOW_BREAKING, RETIRE_CHANGED }

    static final class Slot {
        final String name, signature;
        final int number;
        final boolean retired;

        Slot(String name, String signature, int number, boolean retired) {
            this.name = name;
            this.signature = signature;
            this.number = number;
            this.retired = retired;
        }
    }

    private final String model;
    private final Map<String, NavigableMap<Integer, Slot>> groups = new TreeMap<>();

    private WireLock(String model) { this.model = model; }

    private static boolean valid(int n) {
        return n > 0 && n <= MAX && (n < 19000 || n > 19999) && (n < 2040 || n > 2047);
    }

    static WireLock read(Path path, String model, Change change) throws IOException {
        var lock = new WireLock(model);
        if (Files.notExists(path)) {
            if (change == Change.VERIFY) throw new IllegalArgumentException("Missing " + path + ". " + UPDATE);
            return lock;
        }
        var lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        if (lines.size() < 2 || !(lines.get(0) + "\n" + lines.get(1)).equals(HEADER + model))
            throw new IllegalArgumentException(path + ": expected wire lock version 1 for " + model);
        for (int i = 2; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) continue;
            try {
                boolean retired = line.startsWith("retired ");
                String[] columns = (retired ? line.substring(8) : line).split("\\s+");
                if (columns.length != 4 || !columns[0].matches("type|(?:field|enum)\\.[^\\s.]+"))
                    throw new IllegalArgumentException("Invalid entry");
                String scope = columns[0];
                int number = Integer.parseInt(columns[1]);
                var group = lock.groups.computeIfAbsent(scope, unused -> new TreeMap<>());
                if (!valid(number) || group.containsKey(number))
                    throw new IllegalArgumentException("Reserved, out-of-range or duplicate tag " + number + " in " + scope);
                if (!retired && group.values().stream().anyMatch(s -> !s.retired && s.name.equals(columns[2])))
                    throw new IllegalArgumentException("Duplicate declaration " + columns[2] + " in " + scope);
                group.put(number, new Slot(columns[2], columns[3], number, retired));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(path + ":" + (i + 1) + ": " + ex.getMessage(), ex);
            }
        }
        return lock;
    }

    /** Desired slots are in initial allocation order. Zero means no pinned number. */
    WireLock reconcile(Map<String, List<Slot>> desired, Change change) {
        var previous = migrateRenamedTypes(desired);
        var result = new WireLock(model);
        Set<String> scopes = new TreeSet<>(previous.keySet());
        scopes.addAll(desired.keySet());
        for (String scope : scopes) {
            var old = previous.getOrDefault(scope, Collections.emptyNavigableMap());
            var next = new TreeMap<Integer, Slot>();
            Map<String, Slot> live = new HashMap<>();
            for (Slot slot : old.values()) {
                if (!slot.retired) live.put(slot.name, slot);
                next.put(slot.number, new Slot(slot.name, slot.signature, slot.number, true));
            }
            List<Slot> fields = desired.getOrDefault(scope, List.of());
            Map<Integer, String> pins = new HashMap<>();
            Set<String> names = new HashSet<>();
            for (Slot field : fields) {
                if (!names.add(field.name)) throw new IllegalArgumentException("Duplicate " + scope + "." + field.name);
                if (field.number == 0) continue;
                if (!valid(field.number)) throw new IllegalArgumentException(scope + "." + field.name
                        + ": reserved or invalid @WireTag(" + field.number + ")");
                String other = pins.put(field.number, field.name);
                if (other != null) throw new IllegalArgumentException(scope + ": " + other + " and " + field.name
                        + " both claim @WireTag(" + field.number + ")");
            }
            int free = 1;
            for (Slot field : fields) {
                Slot prior = live.get(field.name);
                int number = field.number;
                String label = scope + "." + field.name;
                if (number != 0) {
                    Slot claimed = old.get(number);
                    if (claimed != null && (claimed.retired || !claimed.name.equals(field.name)
                            && (names.contains(claimed.name) || prior != null)))
                        throw new IllegalArgumentException(label + " claims tag " + number
                                + " already assigned or retired for " + claimed.name);
                    if (prior == null) prior = claimed; // explicit pin preserves a renamed declaration
                }
                if (prior != null) {
                    boolean moved = number != 0 && number != prior.number;
                    boolean changed = !prior.signature.equals(field.signature);
                    if (changed || moved) {
                        if (change != Change.ALLOW_BREAKING && change != Change.RETIRE_CHANGED)
                            throw new IllegalArgumentException(label + " changed from " + prior.number + " "
                                    + prior.signature + " to " + (number == 0 ? prior.number : number) + " "
                                    + field.signature + ". " + UPDATE + " with --allow-breaking to accept the change"
                                    + " or --retire-changed to allocate a fresh tag.");
                        if (change == Change.RETIRE_CHANGED && number == prior.number)
                            throw new IllegalArgumentException(label + ": remove or change @WireTag before retiring it");
                    }
                    if (number == 0 && (!changed || change != Change.RETIRE_CHANGED)) number = prior.number;
                }
                if (number == 0) {
                    while (free <= MAX && (!valid(free) || next.containsKey(free) || pins.containsKey(free))) free++;
                    if (free > MAX) throw new IllegalArgumentException("No free tag in " + scope);
                    number = free++;
                }
                next.put(number, new Slot(field.name, field.signature, number, false));
            }
            if (!next.isEmpty()) result.groups.put(scope, next);
        }
        if (change == Change.VERIFY && !render().equals(result.render())) {
            List<String> before = Arrays.asList(render().split("\n"));
            List<String> after = Arrays.asList(result.render().split("\n"));
            String first = after.stream().filter(line -> !before.contains(line)).findFirst().orElse(model);
            throw new IllegalArgumentException("Stale " + FILE + " for " + model + " near '" + first + "'. " + UPDATE);
        }
        return result;
    }

    // A type pin carries its entire flattened message, including gaps and retired numbers.
    private Map<String, NavigableMap<Integer, Slot>> migrateRenamedTypes(Map<String, List<Slot>> desired) {
        var types = groups.getOrDefault("type", Collections.emptyNavigableMap());
        Map<String, String> renamed = new HashMap<>();
        for (Slot type : desired.getOrDefault("type", List.of())) {
            Slot previous = types.get(type.number);
            if (previous == null || previous.retired || type.name.equals(previous.name)) continue;
            if (groups.containsKey("field." + type.name) || desired.containsKey("field." + previous.name))
                throw new IllegalArgumentException("Cannot merge wire histories of " + type.name + " and " + previous.name);
            renamed.put(previous.name, type.name);
        }
        if (renamed.isEmpty()) return groups;
        var result = new TreeMap<String, NavigableMap<Integer, Slot>>();
        groups.forEach((scope, slots) -> {
            if (!scope.startsWith("field.")) {
                result.put(scope, slots);
                return;
            }
            String owner = scope.substring(6);
            var fields = new TreeMap<Integer, Slot>();
            slots.forEach((n, slot) -> {
                String[] parts = slot.signature.split("/");
                for (int i = 0; i < parts.length; i++) {
                    if (!parts[i].matches("(ref|msg|var):.+")) continue;
                    String target = parts[i].substring(4);
                    parts[i] = parts[i].substring(0, 4) + renamed.getOrDefault(target, target);
                }
                fields.put(n, new Slot(slot.name, String.join("/", parts), n, slot.retired));
            });
            result.put("field." + renamed.getOrDefault(owner, owner), fields);
        });
        return result;
    }

    public int number(String scope, String name) {
        return groups.getOrDefault(scope, Collections.emptyNavigableMap()).values().stream()
                .filter(s -> !s.retired && s.name.equals(name)).findFirst().orElseThrow().number;
    }

    public List<Integer> retired(String scope) {
        var result = new ArrayList<Integer>();
        for (var s : groups.getOrDefault(scope, Collections.emptyNavigableMap()).values())
            if (s.retired) result.add(s.number);
        return List.copyOf(result);
    }

    public String render() {
        var out = new StringBuilder(HEADER).append(model).append('\n');
        groups.forEach((scope, entries) -> {
            out.append('\n');
            entries.values().forEach(s -> {
                if (s.retired) out.append("retired ");
                out.append(scope).append(' ').append(s.number).append(' ').append(s.name)
                        .append(' ').append(s.signature).append('\n');
            });
        });
        return out.toString();
    }

    public void write(Path path) throws IOException {
        String text = render();
        if (Files.exists(path) && Files.readString(path).equals(text)) return;
        Path dir = path.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path temporary = Files.createTempFile(dir, FILE, ".tmp");
        try {
            Files.writeString(temporary, text, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}

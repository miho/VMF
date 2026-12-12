/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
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
 * M. Hoffer, C. Poliwoda, & W. Wittum. (2013). Visual reflection library:
 * A framework for declarative GUI programming on the Java platform.
 * Computing and Visualization in Science, 2013, 16(4), 181–192. http://doi.org/10.1007/s00791-014-0230-y
 */
package eu.mihosoft.vmf.runtime.core.journal;

import eu.mihosoft.vmf.runtime.core.Immutable;
import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.internal.ReflectImpl;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static eu.mihosoft.vmf.runtime.core.journal.ChangeJournal.*;

/** Keeps the original replay's ID table while validating each later segment in isolation. */
final class JournalComposer {
    private final JournalBinding binding;
    private final Set<String> sameObjectIds;
    private final JournalSupport.Workspace workspace = new JournalSupport.Workspace();
    private final ChangeJournal first;
    private final List<Frame> frames;
    private final Cursor combined;

    private final class Cursor {
        final VObject root;
        final Map<String, VObject> objects;
        final JournalReplayer replay;

        Cursor(VObject checkpoint) {
            root = checkpoint.clone();
            objects = workspace.snapshot(root, binding);
            replay = new JournalReplayer(binding, workspace.snapshot(checkpoint, binding), objects, workspace);
            workspace.verifyState(checkpoint, root, binding);
        }
    }

    JournalComposer(JournalBinding binding, Set<String> sameObjectIds, VObject checkpoint, ChangeJournal first) {
        this.binding = binding;
        this.sameObjectIds = Set.copyOf(sameObjectIds);
        this.sameObjectIds.forEach(id -> JournalSupport.requireName(id, "stable object ID"));
        this.first = first;
        combined = new Cursor(checkpoint);
        frames = new ArrayList<>(first.transactions());
        for (Frame frame : frames) combined.replay.applyFrame(frame, combined.root);
    }

    void append(VObject checkpoint, ChangeJournal journal) {
        if (journal.baseSequence() != first.baseSequence() + frames.size()) {
            throw new IllegalArgumentException("Non-adjacent journal at sequence " + journal.baseSequence());
        }
        workspace.verifyState(checkpoint, combined.root, binding);
        Cursor local = new Cursor(checkpoint);
        for (Frame frame : journal.transactions()) {
            List<Operation> edits = new ArrayList<>();
            for (Operation operation : frame.operations()) {
                // In particular, a second creation within this segment must fail even for an opted-in ID.
                local.replay.apply(operation);
                append(operation, local, edits);
            }
            local.replay.verifyGraph(local.root);
            combined.replay.verifyGraph(combined.root);
            workspace.verifyState(local.root, combined.root, binding);
            frames.add(new Frame(frame.sequence(), edits));
        }
    }

    private void append(Operation operation, Cursor local, List<Operation> edits) {
        if (operation.created().isEmpty()) {
            emit(operation, edits);
            return;
        }
        List<Creation> fresh = new ArrayList<>();
        List<Creation> retained = new ArrayList<>();
        for (Creation creation : operation.created()) {
            String id = creation.id();
            VObject previous = combined.objects.get(id);
            if (previous == null) {
                fresh.add(creation);
                continue;
            }
            if (!sameObjectIds.contains(id)) throw new IllegalArgumentException("Ambiguous creation ID " + id);
            VObject current = local.objects.get(id);
            if (previous.getClass() != current.getClass() || !creation.type().equals(binding.type(previous))
                    || !id.equals(binding.id(previous)) || !id.equals(binding.id(current))) {
                throw new IllegalArgumentException("Incompatible retained object " + id);
            }
            retained.add(creation);
        }
        if (retained.isEmpty()) {
            emit(operation, edits);
            return;
        }

        // Scalar keys must be ready on insertion. Links may refer to other objects created by this edit.
        for (Creation creation : retained) reconcile(creation.id(), local, false, edits);
        emit(new Operation(operation.kind(), operation.target(), operation.property(), operation.indices(),
                operation.before(), operation.after(), fresh), edits);
        for (Creation creation : retained) reconcile(creation.id(), local, true, edits);
    }

    private void reconcile(String id, Cursor local, boolean links, List<Operation> edits) {
        VObject previous = combined.objects.get(id);
        VObject current = local.objects.get(id);
        for (var property : ReflectImpl.readProperties(previous.vmf().reflect())) {
            String name = property.getName();
            var type = property.getType();
            if (type.isModelType() != links || JournalSupport.isContainer(previous, name)) continue;
            String key = binding.propertyKey(previous, name);
            Object before = property.get();
            Object after = JournalSupport.property(current, key, binding).get();
            if (type.isMapType()) {
                var oldMap = (Map<?, ?>) before;
                var newMap = (Map<?, ?>) after;
                if (JournalSupport.sameMap(oldMap, newMap)) continue;
                // Two edits retain insertion order even when the keys are identical but reordered.
                if (!oldMap.isEmpty()) emit(mapEdit(id, key, oldMap, true), edits);
                if (!newMap.isEmpty()) emit(mapEdit(id, key, newMap, false), edits);
            } else if (type.isSetType() || type.isListType() || type.isReferenceSetType()) {
                List<Value> oldValues = members(before);
                List<Value> newValues = members(after);
                if (oldValues.equals(newValues)) continue;
                if (type.isSetType() || type.isReferenceSetType() && !property.getMultiplicity().isOrdered()) {
                    var removed = new ArrayList<>(oldValues);
                    removed.removeAll(new HashSet<>(newValues));
                    newValues.removeAll(new HashSet<>(oldValues));
                    if (!removed.isEmpty() || !newValues.isEmpty()) {
                        emit(new Operation(type.isReferenceSetType() ? Kind.REF_SET_EDIT : Kind.SET_EDIT, id, key, List.of(),
                                removed, newValues, List.of()), edits);
                    }
                } else {
                    if (!oldValues.isEmpty()) emit(new Operation(Kind.LIST_REMOVE, id, key, indices(oldValues),
                            oldValues, List.of(), List.of()), edits);
                    if (!newValues.isEmpty()) emit(new Operation(Kind.LIST_ADD, id, key, indices(newValues),
                            List.of(), newValues, List.of()), edits);
                }
            } else {
                Value oldValue = encode(before);
                Value newValue = encode(after);
                if (!oldValue.equals(newValue)) {
                    emit(new Operation(Kind.SET, id, key, List.of(), List.of(oldValue), List.of(newValue), List.of()), edits);
                }
            }
        }
    }

    private Operation mapEdit(String id, String key, Map<?, ?> entries, boolean remove) {
        if (entries.keySet().iterator().next() instanceof String) {
            Map<String, Value> values = new LinkedHashMap<>();
            entries.forEach((k, v) -> values.put((String) k, encode(v)));
            return Operation.mapEdit(id, key, remove ? values : Map.of(), remove ? Map.of() : values);
        }
        Map<Value, Value> values = new LinkedHashMap<>();
        entries.forEach((k, v) -> values.put(encode(k), encode(v)));
        return Operation.typedMapEdit(id, key, remove ? values : Map.of(), remove ? Map.of() : values);
    }

    private static List<Integer> indices(List<Value> values) {
        return IntStream.range(0, values.size()).boxed().collect(Collectors.toList());
    }

    private List<Value> members(Object values) {
        List<Value> result = new ArrayList<>();
        for (Object value : (Iterable<?>) values) result.add(encode(value));
        return result;
    }

    private Value encode(Object value) {
        if (!(value instanceof VObject)) return JournalSupport.scalar(value, binding);
        return new Value(value instanceof Immutable ? ValueKind.IMMUTABLE_REFERENCE : ValueKind.REFERENCE,
                binding.id((VObject) value));
    }

    private void emit(Operation edit, List<Operation> edits) {
        combined.replay.apply(edit);
        edits.add(edit);
    }

    ChangeJournal finish() {
        return new ChangeJournal(first.model(), first.modelVersion(), first.root(), first.checkpoint(),
                first.baseSequence(), frames);
    }
}

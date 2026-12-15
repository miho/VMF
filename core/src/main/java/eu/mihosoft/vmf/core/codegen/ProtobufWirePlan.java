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

import eu.mihosoft.vmf.core.ExternalType;
import eu.mihosoft.vmf.core.WireExtensible;
import eu.mihosoft.vmf.core.WireName;
import eu.mihosoft.vmf.core.WireNullElements;
import eu.mihosoft.vmf.core.WireTag;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Property;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.Type;
import eu.mihosoft.vmf.core.codegen.ResolvedModel.ValueType;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

/** Shared schema and codec decisions. Numbers are assigned only by WireLock. */
public final class ProtobufWirePlan {
    public static final String ENUM = "vmf:protobuf:enum";

    public static final class Field {
        public final Property property;
        public final String name, shape, value, key;
        public final boolean clearable;
        private final int pin;

        Field(Property p, String shape, String value, String key, int pin) {
            property = p;
            name = p.getFormatWireNames().getOrDefault(WireName.PROTOBUF, snake(p.getName()));
            this.shape = shape;
            this.value = value;
            this.key = key;
            this.pin = pin;
            clearable = p.hasDeclaredDefault() && (p.isCollection() || !p.getValueType().isPrimitive());
        }

        public String signature() {
            return shape + "/" + (key == null ? "" : key + "/") + value + (property.isIdProperty() ? "/id" : "");
        }
    }

    private final ResolvedModel model;
    private final Map<String, Class<?>> sources = new HashMap<>();
    private final Map<String, List<Field>> fields = new TreeMap<>();
    private final Map<String, List<Type>> variants = new TreeMap<>();
    private final Set<String> synthetic = new HashSet<>();
    private final Map<String, String> enumTypes = new TreeMap<>();
    private final Map<String, Map<String, Integer>> enums = new TreeMap<>();
    private final WireLock lock;

    public static ProtobufWirePlan prepare(ResolvedModel model, Class<?>[] classes, Path path,
                                           WireLock.Change change) throws IOException {
        return new ProtobufWirePlan(model, classes, WireLock.read(path, model.getNamespace(), change), change);
    }

    private ProtobufWirePlan(ResolvedModel model, Class<?>[] classes, WireLock old, WireLock.Change change) {
        this.model = model;
        Map<String, List<WireLock.Slot>> wanted = new TreeMap<>();
        for (Class<?> source : classes) {
            sources.put(source.getSimpleName(), source);
            ExternalType external = source.getAnnotation(ExternalType.class);
            if (external == null) continue;
            String name = source.getSimpleName();
            String qualified = external.pkgName() + "." + name;
            for (var annotation : model.externalAnnotations(qualified)) {
                if (!ENUM.equals(annotation.getKey())) continue;
                if (enumTypes.put(qualified, name) != null)
                    throw new IllegalArgumentException("Repeated enum declaration " + name);
                List<WireLock.Slot> values = new ArrayList<>();
                for (String constant : annotation.getValue().split(",", -1)) {
                    String symbol = constant.trim();
                    if (!symbol.matches("[a-zA-Z_][a-zA-Z0-9_]*"))
                        throw new IllegalArgumentException("Invalid enum constant " + name + "." + symbol);
                    values.add(new WireLock.Slot(symbol, "constant", 0, false));
                }
                wanted.put("enum." + name, values);
            }
        }
        var concrete = model.getTypes().stream().filter(t -> !t.isInterfaceOnly())
                .sorted(Comparator.comparing(Type::getName)).collect(Collectors.toList());
        for (Type type : model.getTypes()) {
            var members = concrete.stream().filter(t -> t == type || model.isSubtypeOf(t, type.getName()))
                    .collect(Collectors.toList());
            if (!members.isEmpty() && (type.isInterfaceOnly() || members.size() > 1
                    || sources.get(type.getName()).isAnnotationPresent(WireExtensible.class)))
                variants.put(type.getName(), List.copyOf(members));
        }
        List<WireLock.Slot> types = new ArrayList<>();
        wanted.put("type", types);
        for (Type type : concrete) {
            String name = type.getName();
            if (type.isImmutable()) synthetic.add(name);
            if (!type.getTypeParameters().isEmpty())
                throw new IllegalArgumentException("Protobuf needs a closed concrete type: " + name);
            types.add(new WireLock.Slot(name, variants.containsKey(name) ? "variant" : "direct",
                    pin(sources.get(name).getAnnotation(WireTag.class), name), false));
            var properties = new ArrayList<Field>();
            var slots = new ArrayList<WireLock.Slot>();
            Map<Integer, String> pins = new HashMap<>();
            for (Property p : type.getEffectiveProperties()) {
                if (p.getKind() == Property.Kind.CONTAINER) continue;
                var field = field(type, p);
                if (field.pin != 0) {
                    var other = pins.put(field.pin, p.getDeclarationId());
                    if (other != null) throw new IllegalArgumentException(name + ": both " + other
                            + " and " + p.getDeclarationId() + " claim @WireTag(" + field.pin + ")");
                }
                properties.add(field);
                slots.add(new WireLock.Slot(p.getName(), field.signature(), field.pin, false));
            }
            fields.put(name, List.copyOf(properties));
            wanted.put("field." + name, slots);
        }
        lock = old.reconcile(wanted, change);
        for (String name : enumTypes.values()) {
            Map<String, Integer> numbers = new LinkedHashMap<>();
            wanted.get("enum." + name).stream().map(s -> s.name)
                    .sorted(Comparator.comparingInt(n -> lock.number("enum." + name, n)))
                    .forEach(n -> numbers.put(n, lock.number("enum." + name, n)));
            enums.put(name, Collections.unmodifiableMap(numbers));
        }
        fields.replaceAll((owner, props) -> props.stream().sorted(Comparator.comparingInt(f -> tag(owner, f)))
                .collect(Collectors.toUnmodifiableList()));
        ProtobufCapabilities.validate(this);
    }

    private static int pin(WireTag tag, String label) {
        if (tag == null) return 0;
        if (tag.value() <= 0) throw new IllegalArgumentException("Invalid @WireTag on " + label);
        return tag.value();
    }

    private Field field(Type type, Property p) {
        var source = sources.get(type.getName());
        boolean nullable = inherited(source, p.getName(), WireNullElements.class, new HashSet<>()) != null;
        int pin = pin(inherited(source, p.getName(), WireTag.class, new HashSet<>()), p.getDeclarationId());
        var v = p.getValueType();
        String key = p.getKind() == Property.Kind.MAP ? scalar(p, p.getKeyType()) : null;
        String shape = key != null ? "map" : !p.isCollection() ? "single" : p.isUnique()
                ? (p.isOrdered() ? "ordered" : "set") : nullable ? "nullable" : "list";
        if (nullable && (!"nullable".equals(shape) || !p.allowsNullElements() || v.getKind() == ValueType.Kind.MODEL))
            throw new IllegalArgumentException(p.getDeclarationId() + ": @WireNullElements needs an ordinary scalar list");
        if (v.getKind() != ValueType.Kind.MODEL)
            return new Field(p, shape, scalar(p, v), key, pin);
        String target = v.getModelType();
        var declared = model.findType(target).orElseThrow();
        List<Type> choices = variants.getOrDefault(target, List.of(declared));
        boolean reference = p.getKind() == Property.Kind.REFERENCE && choices.stream().anyMatch(t -> !t.isImmutable());
        if (reference) {
            for (var choice : choices) {
                if (choice.isImmutable()) throw new IllegalArgumentException(p.getDeclarationId()
                        + ": mixed immutable values and mutable references require different wire types");
                if (choice.getIdProperty().isEmpty()) synthetic.add(choice.getName());
            }
        } else if (declared.isInterfaceOnly() && !variants.containsKey(target)) {
            throw new IllegalArgumentException(p.getDeclarationId() + ": no concrete implementation for " + target);
        }
        String encoding = reference ? "ref:" : variants.containsKey(target) ? "var:" : "msg:";
        return new Field(p, shape, encoding + target, key, pin);
    }

    private static <A extends Annotation> A inherited(Class<?> owner, String name, Class<A> annotation,
                                                       Set<Class<?>> seen) {
        if (owner == null || !seen.add(owner)) return null;
        for (var method : owner.getDeclaredMethods()) {
            String n = method.getName();
            int prefix = n.startsWith("get") ? 3 : n.startsWith("is") ? 2 : 0;
            if (prefix == 0 || n.length() <= prefix || method.isBridge() || method.getParameterCount() != 0) continue;
            if (name.equals(Character.toLowerCase(n.charAt(prefix)) + n.substring(prefix + 1))
                    && method.isAnnotationPresent(annotation)) return method.getAnnotation(annotation);
        }
        A result = null;
        for (var parent : owner.getInterfaces()) {
            A inherited = inherited(parent, name, annotation, seen);
            if (inherited == null) continue;
            if (result != null && !result.equals(inherited))
                throw new IllegalArgumentException(owner.getName() + "." + name + ": conflicting inherited @"
                        + annotation.getSimpleName() + " values " + result + " and " + inherited);
            result = inherited;
        }
        return result;
    }

    private String scalar(Property p, ValueType v) {
        switch (v.getKind()) {
            case MODEL: case PARAMETER: throw new IllegalArgumentException("Unresolved field " + p.getDeclarationId());
            case EXTERNAL:
                String source = v.getExternalType();
                if (source.equals("java.util.UUID")) return "uuid";
                if (source.equals("java.lang.Object")) return "value";
                if (enumTypes.containsKey(source)) return "enum:" + enumTypes.get(source);
                if (!source.matches("[\\w.$]+")) throw new IllegalArgumentException("Unsupported external "
                        + source + " in " + p.getDeclarationId());
                return "external:" + source;
            default: return v.getKind().name().toLowerCase(Locale.ROOT);
        }
    }

    public static String snake(String name) {
        return name.replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2")
                .replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    public String name(Type type) { return type.getFormatWireTypeNames().getOrDefault(WireName.PROTOBUF, type.getName()); }
    public int tag(String owner, Field field) { return lock.number("field." + owner, field.property.getName()); }
    public int typeId(String name) { return lock.number("type", name); }
    public WireLock lock() { return lock; }
    public ResolvedModel model() { return model; }
    public boolean synthetic(String owner) { return synthetic.contains(owner); }
    public List<Field> fields(String owner) { return fields.getOrDefault(owner, List.of()); }
    public Map<String, List<Type>> variants() { return Collections.unmodifiableMap(variants); }
    public Map<String, Map<String, Integer>> enums() { return Collections.unmodifiableMap(enums); }

    /** Format-independent metadata for the native runtimes. */
    public String metadata(Field f) {
        String result = f.signature() + (f.clearable ? "/clear" : "");
        if (f.value.startsWith("enum:")) result += "/" + enums.get(f.value.substring(5)).entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(","));
        return result;
    }
}

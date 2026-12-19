using System.Text.Json;
using static Mihosoft.Vmf.Runtime.ProtobufWire;

namespace Mihosoft.Vmf.Runtime;

public static partial class SnapshotJson
{
    private sealed partial class SnapshotReader
    {
        private ReferenceMode protoReferences;
        private int immutableDepthLimit;
        private int immutableDepth;

        internal object Decode(Input input, Type declared, ReferenceMode mode)
        {
            protoReferences = mode;
            immutableDepthLimit = input.Depth;
            var definition = DecodeModel(input, declared, VariantRoot(registry, declared), "$");
            return Restore(definition as Definition ?? throw new InvalidDataException("A root cannot be an alias."));
        }

        private object DecodeModel(Input input, Type declared, bool variant, string path)
        {
            SnapshotType type;
            if (variant)
            {
                Require(input.More, "Empty variant.");
                var (id, kind) = input.Tag();
                Require(kind == Bytes, "Invalid variant wire type.");
                var nested = input.Child();
                Require(!input.More, "Multiple variant alternatives.");
                type = registry.Types.SingleOrDefault(t => t.Protobuf?.Number == id
                    && declared.IsAssignableFrom(t.RuntimeType) && t.RuntimeType.Namespace == declared.Namespace)
                    ?? throw new InvalidDataException($"Unknown {declared} variant {id}.");
                input = nested;
            }
            else type = registry.TypeForClass(declared, path);

            var layout = Layout(type);
            var fields = type.Properties.ToDictionary(p => FieldPlan(p).Number);
            var values = new Dictionary<SnapshotProperty, object?>();
            var cleared = new HashSet<int>();
            string? explicitId = null;
            bool first = true;
            while (input.More)
            {
                var (number, wire) = input.Tag();
                if (number == Ref && type.IsImmutable)
                {
                    Require(first && wire == Bytes, "Invalid immutable alias.");
                    string alias = input.Text();
                    Require(alias.Length != 0 && !input.More, "Immutable alias must be the only field.");
                    return new ReferenceId(alias, type);
                }
                first = false;
                if (number == Id && layout.Synthetic)
                {
                    Require(explicitId == null && wire == Bytes, "Invalid synthetic ID.");
                    explicitId = input.Text();
                }
                else if (number == Cleared)
                {
                    Require(wire is Varint or Bytes, "Invalid clear encoding.");
                    if (wire == Varint) Clear(input, cleared);
                    else
                    {
                        var packed = input.Child(false);
                        while (packed.More) Clear(packed, cleared);
                    }
                }
                else if (fields.TryGetValue(number, out var property))
                {
                    string location = ChildPath(path, property.ModelName);
                    var plan = FieldPlan(property);
                    if (!values.TryGetValue(property, out var existing)) plan.CheckEnum(property);
                    else Require(property.IsCollection || property.IsMap, $"Duplicate field at {location}.");
                    if (property.IsMap)
                    {
                        Require(wire == Bytes, "Expected map entry.");
                        var entries = (Dictionary<object, object?>?)existing ?? new(ScalarEquality<object>.Instance);
                        DecodeEntry(input.Child(), entries, property, plan, location);
                        values[property] = entries;
                    }
                    else if (property.IsCollection)
                    {
                        var items = (List<object?>?)existing ?? [];
                        DecodeItems(input, wire, items, property, plan, location);
                        values[property] = items;
                    }
                    else values[property] = DecodeValue(input, wire, property, plan.Kind, location);
                }
                else input.Skip(wire);
            }

            var result = new Definition(type, path, explicitId);
            string? identity = explicitId;
            foreach (var property in type.Properties)
            {
                var plan = FieldPlan(property);
                bool present = values.TryGetValue(property, out object? value);
                bool clear = cleared.Contains(plan.Number);
                Require(!present || !clear, $"Field both present and cleared at {path}.{property.ModelName}.");
                var location = ChildPath(path, property.ModelName);
                if (plan.Kind.StartsWith("ref:", StringComparison.Ordinal) && protoReferences != ReferenceMode.Ids)
                {
                    Require(protoReferences == ReferenceMode.Omit || !present, $"Reference at {location}.");
                    continue;
                }
                if (!present && !(clear && plan.Clearable))
                {
                    if (property.StageBuilderDefault != null)
                        result.Fields.Add(new(property, location, null, UsesStagedDefault: true));
                    continue;
                }
                if (property.IsMap)
                {
                    var entries = (Dictionary<object, object?>?)value;
                    CheckScalarCapacity(property, entries?.Count ?? 0, location);
                    value = entries?.Select(e => new ScalarMapEntry(e.Key, e.Value)).ToArray() ?? [];
                }
                else if (property.IsCollection)
                {
                    object?[] items = ((List<object?>?)value)?.ToArray() ?? [];
                    if (property.IsScalarCollection)
                    {
                        CheckScalarCapacity(property, items.Length, location);
                        if (property.HasUniqueMembers)
                        {
                            var seen = new HashSet<object>(ScalarEquality<object>.Instance);
                            foreach (object? item in items)
                                Require(item != null && seen.Add(item), $"Duplicate or null set member at {location}.");
                        }
                    }
                    value = items;
                }
                else if (property.IsIdProperty && value != null) identity = FormatDeclaredId(value);
                result.Fields.Add(new(property, location, value));
            }
            if (identity != null)
                Require(identity.Length != 0 && definitions.TryAdd(identity, result), $"Duplicate or empty ID at {path}.");
            return result;
        }

        private static void Clear(Input input, HashSet<int> cleared)
        {
            ulong tag = input.UInt();
            Require(tag is > 0 and <= 536870911, "Invalid cleared field number.");
            cleared.Add((int)tag);
        }

        private void DecodeEntry(Input entry, Dictionary<object, object?> entries, SnapshotProperty property,
            ProtobufField plan, string path)
        {
            object? key = null, value = null;
            bool present = false;
            while (entry.More)
            {
                var (part, wire) = entry.Tag();
                if (part == 1 && key == null) key = DecodeValue(entry, wire, property, plan.Key!, path);
                else if (part == 2 && !present)
                {
                    value = DecodeValue(entry, wire, property, plan.Kind, path);
                    present = true;
                }
                else
                {
                    Require(part > 2, $"Duplicate map field at {path}.");
                    entry.Skip(wire);
                }
            }
            Require(key != null && entries.TryAdd(key, value), $"Missing or duplicate map key at {path}.");
        }

        private void DecodeItems(Input input, int wire, List<object?> items, SnapshotProperty property,
            ProtobufField plan, string path)
        {
            int kind = ProtobufWire.Encoding(plan.Kind);
            if (plan.NullableElements)
            {
                Require(wire == Bytes, $"Expected nullable wrapper at {path}.");
                var wrapper = input.Child();
                object? value = null;
                bool present = false;
                while (wrapper.More)
                {
                    var (number, encoding) = wrapper.Tag();
                    if (number != 1) wrapper.Skip(encoding);
                    else
                    {
                        Require(!present, "Repeated wrapper value.");
                        value = DecodeValue(wrapper, encoding, property, plan.Kind, path);
                        present = true;
                    }
                }
                items.Add(value);
            }
            else if (wire == Bytes && kind != Bytes)
            {
                var packed = input.Child(false);
                while (packed.More) items.Add(DecodeValue(packed, kind, property, plan.Kind, path));
            }
            else items.Add(DecodeValue(input, wire, property, plan.Kind, IndexPath(path, items.Count)));
        }

        private object? DecodeValue(Input input, int wire, SnapshotProperty property, string kind, string path)
        {
            Require(wire == ProtobufWire.Encoding(kind), $"Invalid wire type at {path}.");
            switch (kind)
            {
                case "boolean": return input.UInt() != 0;
                case "char": return checked((char)input.UInt());
                case "int8": return checked((sbyte)input.Zigzag());
                case "int16": return checked((short)input.Zigzag());
                case "int32": return checked((int)unchecked((long)input.UInt()));
                case "int64": return unchecked((long)input.UInt());
                case "float32": return BitConverter.UInt32BitsToSingle(input.Word());
                case "float64": return BitConverter.UInt64BitsToDouble(input.Wide());
                case "string": return input.Text();
                case "uuid": return Guid.ParseExact(input.Text(), "D");
                case "value": return ProtobufValues.Read(input.Child());
            }
            if (kind.StartsWith("ref:", StringComparison.Ordinal)) return new ReferenceId(input.Text());
            if (kind.StartsWith("enum:", StringComparison.Ordinal))
            {
                int code = checked((int)input.UInt());
                if (!FieldPlan(property).Names!.TryGetValue(code, out var name))
                    throw new InvalidDataException($"Unknown enum code {code} at {path}.");
                return registry.ExternalValues.Require(property, path).Decode(
                    JsonSerializer.SerializeToElement(name, SnapshotValueJsonContext.Default.String), path);
            }
            if (kind.StartsWith("external:", StringComparison.Ordinal))
            {
                object? tree = ProtobufValues.Read(input.Child());
                return registry.ExternalValues.Require(property, path).Decode(
                    JsonSerializer.SerializeToElement(tree, SnapshotValueJsonContext.Default.Object), path);
            }
            return DecodeModel(input.Child(), property.ValueType, kind.StartsWith("var:", StringComparison.Ordinal), path);
        }
    }
}

using System.Collections;
using static Mihosoft.Vmf.Runtime.ProtobufWire;

namespace Mihosoft.Vmf.Runtime;

public static partial class SnapshotJson
{
    private sealed partial class SnapshotWriter
    {
        internal byte[] Encode(object root, Type declared, int limit, int depth)
        {
            var output = new Output(limit, depth);
            EncodeModel(output, Prepare(root, declared), VariantRoot(registry, declared));
            return output.ToArray();
        }

        private void EncodeModel(Output output, Definition model, bool variant)
        {
            var layout = Layout(model.Type);
            if (variant)
            {
                var body = output.Child();
                EncodeModel(body, model, false);
                output.Message(layout.Number, body);
                return;
            }

            if (model.Type.IsImmutable && syntheticIdFields.Contains(model.Instance) && !writtenIds.Add(model.Instance))
            {
                output.Tag(Ref, Bytes);
                output.Text(ids[model.Instance]);
                return;
            }
            var fields = model.Fields.OrderBy(f => FieldPlan(f.Property).Number).ToArray();
            Output? clears = null;
            foreach (var field in fields)
            {
                var plan = FieldPlan(field.Property);
                if (plan.Clearable && field.Value is null or ICollection { Count: 0 })
                {
                    clears ??= output.Child(false);
                    clears.UInt((ulong)plan.Number);
                }
            }

            void Metadata()
            {
                if (layout.Synthetic && syntheticIdFields.Contains(model.Instance))
                {
                    output.Tag(Id, Bytes);
                    output.Text(ids[model.Instance]);
                }
                if (clears != null) output.Message(Cleared, clears);
            }

            bool metadata = false;
            foreach (var field in fields)
            {
                var plan = FieldPlan(field.Property);
                if (!metadata && plan.Number > Cleared)
                {
                    Metadata();
                    metadata = true;
                }
                if (field.Value == null) continue;
                plan.CheckEnum(field.Property);
                if (field.Value is List<ScalarMapEntry> entries)
                {
                    foreach (var pair in entries)
                    {
                        var entry = output.Child();
                        Element(entry, 1, plan, plan.Key!, pair.Key);
                        if (pair.Value != null) Element(entry, 2, plan, plan.Kind, pair.Value);
                        output.Message(plan.Number, entry);
                    }
                }
                else if (field.Value is List<object?> items)
                {
                    if (items.Count == 0) continue;
                    bool pack = !plan.NullableElements && ProtobufWire.Encoding(plan.Kind) != Bytes;
                    var packed = pack ? output.Child(false) : null;
                    foreach (object? item in items)
                    {
                        if (plan.NullableElements)
                        {
                            var wrapper = output.Child();
                            if (item != null) Element(wrapper, 1, plan, plan.Kind, item);
                            output.Message(plan.Number, wrapper);
                        }
                        else
                        {
                            Require(item != null || plan.Kind == "value", $"Null element in {field.Property.ModelName}.");
                            Element(packed ?? output, pack ? 0 : plan.Number, plan, plan.Kind, item);
                        }
                    }
                    if (packed != null) output.Message(plan.Number, packed);
                }
                else Element(output, plan.Number, plan, plan.Kind, field.Value);
            }
            if (!metadata) Metadata();
        }

        private void Element(Output output, int tag, ProtobufField plan, string kind, object? item)
        {
            if (item is Definition definition)
            {
                var nested = output.Child();
                EncodeModel(nested, definition, kind.StartsWith("var:", StringComparison.Ordinal));
                output.Message(tag, nested);
                return;
            }
            if ((item is EmbeddedValue && plan.Codes == null) || item == null)
            {
                var nested = output.Child();
                if (item is EmbeddedValue tree) ProtobufValues.Write(nested, tree.Content);
                output.Message(tag, nested);
                return;
            }

            if (tag != 0) output.Tag(tag, ProtobufWire.Encoding(kind));
            switch (item)
            {
                case MutableReference reference: output.Text(ids[reference.Target]); break;
                case EmbeddedValue symbol:
                    string name = symbol.Content.GetString()!;
                    Require(plan.Codes!.ContainsKey(name), "Unknown enum symbol.");
                    output.UInt((ulong)plan.Codes[name]);
                    break;
                case bool flag: output.UInt(flag ? 1UL : 0UL); break;
                case char code: output.UInt(code); break;
                case sbyte tiny: output.Zigzag(tiny); break;
                case short small: output.Zigzag(small); break;
                case int number: output.UInt(unchecked((ulong)number)); break;
                case long wide: output.UInt(unchecked((ulong)wide)); break;
                case float single: output.Word(float.IsNaN(single) ? 0x7fc00000 : BitConverter.SingleToUInt32Bits(single)); break;
                case double real: output.Wide(double.IsNaN(real) ? 0x7ff8000000000000 : BitConverter.DoubleToUInt64Bits(real)); break;
                case string text: output.Text(text); break;
                case Guid uuid: output.Text(uuid.ToString("D")); break;
                default: throw new InvalidDataException($"Unsupported Protobuf value for {kind}.");
            }
        }
    }
}

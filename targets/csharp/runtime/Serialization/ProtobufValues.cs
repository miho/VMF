using System.Text.Json;
using static Mihosoft.Vmf.Runtime.ProtobufWire;

namespace Mihosoft.Vmf.Runtime;

/// <summary>The shared vmf.Value message, used only for external and untyped values.</summary>
internal static class ProtobufValues
{
    internal static void Write(Output output, JsonElement value)
    {
        switch (value.ValueKind)
        {
            case JsonValueKind.Null: return;
            case JsonValueKind.True:
            case JsonValueKind.False:
                output.Tag(1, Varint);
                output.UInt(value.GetBoolean() ? 1UL : 0UL);
                return;
            case JsonValueKind.Number:
                if (value.TryGetInt64(out long integer))
                {
                    output.Tag(2, Varint);
                    output.Zigzag(integer);
                }
                else
                {
                    Require(value.GetRawText().AsSpan().IndexOfAny('.', 'e', 'E') >= 0, "Integer outside int64.");
                    output.Tag(3, Fixed64);
                    output.Wide(BitConverter.DoubleToUInt64Bits(value.GetDouble()));
                }
                return;
            case JsonValueKind.String:
                output.Tag(4, Bytes);
                output.Text(value.GetString()!);
                return;
            case JsonValueKind.Array:
                var list = output.Child();
                foreach (var item in value.EnumerateArray())
                {
                    var child = list.Child();
                    Write(child, item);
                    list.Message(1, child);
                }
                output.Message(5, list);
                return;
            case JsonValueKind.Object:
                var map = output.Child();
                foreach (var pair in value.EnumerateObject())
                {
                    var entry = map.Child();
                    entry.Tag(1, Bytes);
                    entry.Text(pair.Name);
                    var child = entry.Child();
                    Write(child, pair.Value);
                    entry.Message(2, child);
                    map.Message(1, entry);
                }
                output.Message(6, map);
                return;
            default: throw new InvalidDataException("Unsupported vmf.Value.");
        }
    }

    internal static object? Read(Input input)
    {
        if (!input.More) return null;
        object result = input.Tag() switch
        {
            (1, Varint) => input.UInt() != 0,
            (2, Varint) => input.Zigzag(),
            (3, Fixed64) => BitConverter.UInt64BitsToDouble(input.Wide()),
            (4, Bytes) => input.Text(),
            (5, Bytes) => ReadList(input.Child()),
            (6, Bytes) => ReadMap(input.Child()),
            _ => throw new InvalidDataException("Unknown vmf.Value alternative."),
        };
        Require(!input.More, "Multiple vmf.Value alternatives.");
        return result;
    }

    private static List<object?> ReadList(Input input)
    {
        var items = new List<object?>();
        while (input.More)
        {
            var (number, wire) = input.Tag();
            if (number != 1) input.Skip(wire);
            else
            {
                Require(wire == Bytes, "Invalid vmf.ValueList.");
                items.Add(Read(input.Child()));
            }
        }
        return items;
    }

    private static Dictionary<string, object?> ReadMap(Input input)
    {
        var map = new Dictionary<string, object?>(StringComparer.Ordinal);
        while (input.More)
        {
            var (number, wire) = input.Tag();
            if (number != 1)
            {
                input.Skip(wire);
                continue;
            }
            Require(wire == Bytes, "Invalid vmf.ValueMap.");
            var entry = input.Child();
            string? key = null;
            object? value = null;
            bool present = false;
            while (entry.More)
            {
                var (part, kind) = entry.Tag();
                if (part == 1 && kind == Bytes && key == null) key = entry.Text();
                else if (part == 2 && kind == Bytes && !present)
                {
                    value = Read(entry.Child());
                    present = true;
                }
                else
                {
                    Require(part > 2, "Invalid map entry.");
                    entry.Skip(kind);
                }
            }
            Require(key != null && map.TryAdd(key, value), "Missing or duplicate map key.");
        }
        return map;
    }
}

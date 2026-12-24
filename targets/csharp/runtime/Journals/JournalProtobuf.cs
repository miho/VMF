using static Mihosoft.Vmf.Runtime.ProtobufWire;

namespace Mihosoft.Vmf.Runtime;

/// <summary>Preview codec for the portable edits in journal-v1.proto.</summary>
public static class JournalProtobuf
{
    private const int Limit = 16 * 1024 * 1024;
    private const long MaxSequence = (1L << 53) - 1;

    public static byte[] Write(ChangeJournal journal)
    {
        var output = new Output(Limit, 8);
        output.Tag(1, Varint); output.UInt(ChangeJournal.Version);
        output.Tag(2, Bytes); output.Text(journal.Model);
        output.Tag(3, Varint); output.UInt((uint)journal.ModelVersion);
        output.Tag(4, Bytes); output.Text(journal.Root);
        output.Tag(5, Bytes); output.Text(journal.Checkpoint);
        if (journal.BaseSequence != 0) Position(output, 6, journal.BaseSequence);
        foreach (var frame in journal.Transactions)
        {
            var next = output.Child();
            Position(next, 1, frame.Sequence);
            foreach (var operation in frame.Operations) WriteEdit(next, operation);
            output.Message(7, next);
        }
        return output.ToArray();
    }

    private static void Position(Output output, int field, long sequence)
    {
        Require(sequence <= MaxSequence, "Sequence exceeds portable range.");
        output.Tag(field, Varint);
        output.UInt((ulong)sequence);
    }

    private static void WriteEdit(Output frame, JournalOperation op)
    {
        var edit = frame.Child();
        edit.Tag(1, Varint);
        edit.UInt(op switch
        {
            JournalSet => 1,
            JournalListEdit { Kind: JournalListEditKind.Add } => 2,
            JournalListEdit { Kind: JournalListEditKind.Remove } => 3,
            JournalListEdit { Kind: JournalListEditKind.Set } => 4,
            JournalMapEdit { TypedKeys: false } => 5,
            JournalMapEdit => 6,
            JournalMembershipEdit { References: false } => 7,
            JournalMembershipEdit => 8,
            _ => throw new InvalidDataException("Unsupported portable edit."),
        });
        edit.Tag(2, Bytes); edit.Text(op.Target);
        edit.Tag(3, Bytes); edit.Text(op.Property);
        if (op is JournalListEdit list)
        {
            var packed = edit.Child(false);
            foreach (int i in list.Indices) packed.UInt((uint)i);
            edit.Message(4, packed);
            foreach (var value in list.Before) WriteValue(edit, 5, value);
            foreach (var value in list.After) WriteValue(edit, 6, value);
        }
        else if (op is JournalSet set)
        {
            WriteValue(edit, 5, set.Before);
            WriteValue(edit, 6, set.After);
        }
        else if (op is JournalMembershipEdit members)
        {
            foreach (var value in members.Removed) WriteValue(edit, 5, Member(value));
            foreach (var value in members.Added) WriteValue(edit, 6, Member(value));
        }
        else if (op is JournalMapEdit map)
        {
            foreach (var value in Flatten(map.Before)) WriteValue(edit, 5, value);
            foreach (var value in Flatten(map.After)) WriteValue(edit, 6, value);
        }
        foreach (var item in op.Created)
        {
            var creation = edit.Child();
            creation.Tag(1, Bytes); creation.Text(item.Id);
            creation.Tag(2, Bytes); creation.Text(item.Type);
            void Property(int field, string key, IEnumerable<JournalValue> values)
            {
                var property = creation.Child();
                property.Tag(1, Bytes); property.Text(key);
                foreach (var value in values) WriteValue(property, 2, value);
                creation.Message(field, property);
            }
            foreach (var (key, values) in item.Properties) Property(3, key, values);
            foreach (var (key, entries) in item.MapProperties) Property(4, key, Flatten(entries));
            foreach (var (key, entries) in item.TypedMapProperties) Property(5, key, Flatten(entries));
            foreach (var (key, values) in item.SetProperties) Property(6, key, values.Select(Member));
            edit.Message(7, creation);
        }
        frame.Message(2, edit);
    }

    // Native map/set equality disagrees on the sign of zero. Values remain exact.
    private static JournalValue Member(JournalValue value)
    {
        Require(value.Kind is not ("FLOAT" or "DOUBLE"), "Nonportable floating-point membership.");
        return value;
    }

    private static IEnumerable<JournalValue> Flatten(IEnumerable<JournalMapEntry> entries)
    {
        foreach (var pair in entries) { yield return Member(pair.Key); yield return pair.Value; }
    }

    private static List<JournalMapEntry> Entries(List<JournalValue> values)
    {
        Require(values.Count % 2 == 0, "Incomplete map entry.");
        var entries = new List<JournalMapEntry>();
        for (int i = 0; i < values.Count; i += 2) entries.Add(new(Member(values[i]), values[i + 1]));
        return entries;
    }

    private static void WriteValue(Output parent, int field, JournalValue value)
    {
        var output = parent.Child();
        switch (value.Kind)
        {
            case "NULL": output.Message(1, output.Child()); break;
            case "BOOLEAN": output.Tag(2, Varint); output.UInt((bool)value.Value! ? 1UL : 0UL); break;
            case "BYTE": output.Tag(3, Varint); output.Zigzag((sbyte)value.Value!); break;
            case "SHORT": output.Tag(4, Varint); output.Zigzag((short)value.Value!); break;
            case "INT": output.Tag(5, Varint); output.Zigzag((int)value.Value!); break;
            case "LONG": output.Tag(6, Varint); output.Zigzag((long)value.Value!); break;
            case "FLOAT":
                var f = (float)value.Value!;
                output.Tag(7, Fixed32); output.Word(float.IsNaN(f) ? 0x7fc00000 : BitConverter.SingleToUInt32Bits(f));
                break;
            case "DOUBLE":
                var d = (double)value.Value!;
                output.Tag(8, Fixed64); output.Wide(double.IsNaN(d) ? 0x7ff8000000000000 : BitConverter.DoubleToUInt64Bits(d));
                break;
            case "CHAR": output.Tag(9, Varint); output.UInt((char)value.Value!); break;
            case "STRING": output.Tag(10, Bytes); output.Text(value.Text!); break;
            case "REFERENCE": output.Tag(11, Bytes); output.Text(value.Text!); break;
            default: throw new InvalidDataException("Unsupported portable value " + value.Kind);
        }
        parent.Message(field, output);
    }

    // Reject duplicate singular fields instead of using the last occurrence.
    private static (int, int) Next(Input input, int lastSingular, ref int seen)
    {
        var tag = input.Tag();
        if (tag.Number <= lastSingular)
        {
            Require((seen & (1 << tag.Number)) == 0, "Duplicate journal field.");
            seen |= 1 << tag.Number;
        }
        return tag;
    }

    private static InvalidDataException Unknown() => new("Unknown journal field or incorrect wire type.");

    private static long Number(Input input, long max = int.MaxValue)
    {
        ulong value = input.UInt();
        Require(value <= (ulong)max, "Journal integer out of range.");
        return (long)value;
    }

    public static ChangeJournal Read(ReadOnlyMemory<byte> data)
    {
        Require(data.Length <= Limit, "Protobuf size limit exceeded.");
        var input = new Input(data, 8);
        int seen = 0, version = 0, modelVersion = 0;
        string model = "", root = "", checkpoint = "";
        long start = 0;
        var frames = new List<JournalFrame>();
        while (input.More)
        {
            switch (Next(input, 6, ref seen))
            {
                case (1, Varint): version = (int)Number(input); break;
                case (2, Bytes): model = input.Text(); break;
                case (3, Varint): modelVersion = (int)Number(input); break;
                case (4, Bytes): root = input.Text(); break;
                case (5, Bytes): checkpoint = input.Text(); break;
                case (6, Varint): start = Number(input, MaxSequence); break;
                case (7, Bytes): frames.Add(ReadFrame(input.Child())); break;
                default: throw Unknown();
            }
        }
        Require(version == ChangeJournal.Version, "Unsupported journal version.");
        return new(model, modelVersion, root, checkpoint, start, frames);
    }

    private static JournalFrame ReadFrame(Input input)
    {
        int seen = 0;
        long sequence = 0;
        var edits = new List<JournalOperation>();
        while (input.More)
        {
            switch (Next(input, 1, ref seen))
            {
                case (1, Varint): sequence = Number(input, MaxSequence); break;
                case (2, Bytes): edits.Add(ReadEdit(input.Child())); break;
                default: throw Unknown();
            }
        }
        return new(sequence, edits);
    }

    private static JournalOperation ReadEdit(Input input)
    {
        int seen = 0, kind = 0;
        string target = "", property = "";
        var indices = new List<int>();
        var before = new List<JournalValue>();
        var after = new List<JournalValue>();
        var created = new List<JournalCreation>();
        while (input.More)
        {
            switch (Next(input, 3, ref seen))
            {
                case (1, Varint): kind = (int)Number(input, 8); break;
                case (2, Bytes): target = input.Text(); break;
                case (3, Bytes): property = input.Text(); break;
                case (4, Varint): indices.Add((int)Number(input)); break;
                case (4, Bytes):
                    var packed = input.Child(false);
                    while (packed.More) indices.Add((int)Number(packed));
                    break;
                case (5, Bytes): before.Add(ReadValue(input.Child())); break;
                case (6, Bytes): after.Add(ReadValue(input.Child())); break;
                case (7, Bytes): created.Add(ReadCreation(input.Child())); break;
                default: throw Unknown();
            }
        }
        if (kind == 1)
        {
            Require(indices.Count == 0 && before.Count == 1 && after.Count == 1, "Invalid SET operation.");
            return new JournalSet(target, property, before[0], after[0], created);
        }
        if (kind >= 5)
        {
            Require(indices.Count == 0 && (kind == 8 || created.Count == 0), "Invalid membership edit.");
            if (kind <= 6) return new JournalMapEdit(target, property, kind == 6, Entries(before), Entries(after));
            return new JournalMembershipEdit(target, property, kind == 8, before.Select(Member), after.Select(Member), created);
        }
        var action = kind switch
        {
            2 => JournalListEditKind.Add, 3 => JournalListEditKind.Remove, 4 => JournalListEditKind.Set,
            _ => throw new InvalidDataException("Missing journal edit kind."),
        };
        return new JournalListEdit(action, target, property, indices, before, after, created);
    }

    private static JournalCreation ReadCreation(Input input)
    {
        int seen = 0;
        string id = "", type = "";
        var properties = new Dictionary<string, IReadOnlyList<JournalValue>>(StringComparer.Ordinal);
        var maps = new Dictionary<string, IReadOnlyList<JournalMapEntry>>(StringComparer.Ordinal);
        var typed = new Dictionary<string, IReadOnlyList<JournalMapEntry>>(StringComparer.Ordinal);
        var sets = new Dictionary<string, IReadOnlyList<JournalValue>>(StringComparer.Ordinal);
        while (input.More)
        {
            switch (Next(input, 2, ref seen))
            {
                case (1, Bytes): id = input.Text(); break;
                case (2, Bytes): type = input.Text(); break;
                case (int field, Bytes) when field is >= 3 and <= 6:
                    var (key, values) = ReadProperty(input.Child());
                    bool added = field switch
                    {
                        3 => properties.TryAdd(key, values),
                        4 => maps.TryAdd(key, Entries(values)),
                        5 => typed.TryAdd(key, Entries(values)),
                        _ => sets.TryAdd(key, values.Select(Member).ToArray())
                    };
                    Require(added, "Duplicate creation property.");
                    break;
                default: throw Unknown();
            }
        }
        return new(id, type, properties, maps, typed, sets);
    }

    private static (string, List<JournalValue>) ReadProperty(Input input)
    {
        int seen = 0;
        string key = "";
        var values = new List<JournalValue>();
        while (input.More)
        {
            switch (Next(input, 1, ref seen))
            {
                case (1, Bytes): key = input.Text(); break;
                case (2, Bytes): values.Add(ReadValue(input.Child())); break;
                default: throw Unknown();
            }
        }
        return (key, values);
    }

    private static JournalValue ReadValue(Input input)
    {
        var result = input.Tag() switch
        {
            (1, Bytes) when !input.Child().More => JournalValue.FromScalar(null),
            (2, Varint) => JournalValue.FromScalar(Number(input, 1) != 0),
            (3, Varint) => JournalValue.FromScalar(checked((sbyte)input.Zigzag())),
            (4, Varint) => JournalValue.FromScalar(checked((short)input.Zigzag())),
            (5, Varint) => JournalValue.FromScalar(checked((int)input.Zigzag())),
            (6, Varint) => JournalValue.FromScalar(input.Zigzag()),
            (7, Fixed32) => JournalValue.FromScalar(BitConverter.UInt32BitsToSingle(input.Word())),
            (8, Fixed64) => JournalValue.FromScalar(BitConverter.UInt64BitsToDouble(input.Wide())),
            (9, Varint) => JournalValue.FromScalar((char)Number(input, char.MaxValue)),
            (10, Bytes) => JournalValue.FromScalar(input.Text()),
            (11, Bytes) => JournalValue.Reference(input.Text()),
            _ => throw Unknown(),
        };
        Require(!input.More, "Multiple alternatives in journal value.");
        return result;
    }
}

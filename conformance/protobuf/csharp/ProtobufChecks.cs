using System.Globalization;
using System.Text.Json;
using Mihosoft.Vmf.Runtime;
using Eu.Mihosoft.Vmf.Portable.Documents;
using CollectionsModel = Eu.Mihosoft.Vmf.Portable.Collections;
using External = Eu.Mihosoft.Vmf.Portable.Externals;
using Scalar = Eu.Mihosoft.Vmf.Portable.Scalars;
using Tree = Eu.Mihosoft.Vmf.Portable.Tree;

namespace Vmf.Portable;

internal static class ProtobufChecks
{
    private static void Check(bool success, string detail)
    {
        if (!success) throw new InvalidOperationException(detail);
    }

    private static void Reject(Action attempt)
    {
        try { attempt(); }
        catch (InvalidDataException) { return; }
        throw new InvalidOperationException("Accepted invalid Protobuf.");
    }

    internal static void Run(string directory, string vectors, bool cpp)
    {
        CheckVectors(vectors);
        var registry = ModelSnapshot.Registry;
        var input = File.ReadAllBytes(Path.Combine(directory, cpp ? "cpp-reply.pb" : "catalog.pb"));
        var model = SnapshotProtobuf.Read<Catalog>(input, registry);
        var items = model.Main!.Items;
        Check(model.Serial == 9007199254740993L && model.Serials.SequenceEqual(new long?[] { long.MinValue, -1, 0, long.MaxValue }),
            "exact int64 values");
        Check(double.IsNegative(model.Ratio) && model.Ratio == 0 && model.Active == cpp && model.Optional == (cpp ? null : 0),
            "signed zero and presence");
        Check(items[0] is Tool tool && tool.Size == (cpp ? 23 : 17) && model.Highlights.Count == 2
            && ReferenceEquals(model.Highlights[0], items[0]) && ReferenceEquals(model.Highlights[1], items[0])
            && ReferenceEquals(model.Favorite, items[cpp ? 1 : 0]), "shared references and variant");
        Check(SnapshotProtobuf.Write(model, registry).SequenceEqual(input), "cross-runtime canonical bytes");
        model.Title = "Workshop / .NET";
        model.Count = 123;
        File.WriteAllBytes(Path.Combine(directory, cpp ? "cpp-net-reply.pb" : "net-reply.pb"),
            SnapshotProtobuf.Write(model, registry));
        Console.WriteLine($"C# read and edited the {(cpp ? "C++" : "Java")} catalog.");

        var collections = CollectionsModel.ModelSnapshot.Registry;
        var data = new CollectionsModel.Catalog();
        var item = new CollectionsModel.Item { Sku = "ABC" };
        data.Items.Add(item);
        data.Bindings.Add(new CollectionsModel.Binding { Target = item });
        data.Labels[0] = null;
        data.Labels[-1] = "minus";
        data.Codes.Add(42);
        var restored = SnapshotProtobuf.Read<CollectionsModel.Catalog>(SnapshotProtobuf.Write(data, collections), collections);
        Check(ReferenceEquals(restored.Items[0], restored.Bindings[0].Target) && ReferenceEquals(restored, restored.Items[0].Catalog),
            "reference key and inverse containment");
        Check(restored.Labels.Keys.SequenceEqual([0, -1]) && restored.Labels[0] == null && restored.Codes.Contains(42),
            "maps and sets");
        var presets = new CollectionsModel.Presets();
        presets.Limits.Clear();
        presets.Ports.Clear();
        presets.Stages.Clear();
        presets.Tags.Clear();
        var empty = SnapshotProtobuf.Read<CollectionsModel.Presets>(SnapshotProtobuf.Write(presets, collections), collections);
        Check(empty.Ports.Count + empty.Limits.Count + empty.Stages.Count + empty.Tags.Count == 0, "cleared defaults");
        var external = External.ModelSnapshot.Registry;
        var sensor = new External.Sensor
        {
            Id = Guid.Parse("29e1d406-39e7-479c-9a7a-f728f125e203"), Range = new Hosts.Distance(1.25),
            Payload = new List<object?> { long.MinValue, "a", true, null, 1.5 }, Threshold = null
        };
        var reading = SnapshotProtobuf.Read<External.Sensor>(SnapshotProtobuf.Write(sensor, external), external);
        Check(reading.Range!.Equals(sensor.Range) && reading.Id == sensor.Id && reading.Threshold == null
            && ((List<object?>)reading.Payload!)[0] is long.MinValue, "external and untyped values");

        Reject(() => SnapshotProtobuf.Read<Catalog>(input, registry, maxBytes: input.Length - 1));
        Reject(() => SnapshotProtobuf.Read<Catalog>(input, registry, maxDepth: 3));
        Reject(() => SnapshotProtobuf.Read<Tree.Box>(Convert.FromHexString("0a080a060a040a020a00"),
            Tree.ModelSnapshot.Registry, maxDepth: 4));
        Reject(() => SnapshotProtobuf.Read<Scalar.Scalars>(Convert.FromHexString("508002"), Scalar.ModelSnapshot.Registry));
        Reject(() => SnapshotProtobuf.Read<CollectionsModel.Catalog>(Convert.FromHexString("2202080022020800"), collections));
        Reject(() => SnapshotProtobuf.Read<CollectionsModel.Catalog>(Convert.FromHexString("12020101"), collections));
        foreach (var invalid in File.ReadLines(Path.Combine(Path.GetDirectoryName(vectors)!, "invalid-catalog.txt")))
            Reject(() => SnapshotProtobuf.Read<Catalog>(Convert.FromHexString(invalid), registry));
        var random = new Random(136);
        for (int i = 0; i < 1000; i++)
        {
            var mutation = input.ToArray();
            mutation[random.Next(mutation.Length)] ^= (byte)(1 << random.Next(8));
            Catalog copy;
            try { copy = SnapshotProtobuf.Read<Catalog>(mutation, registry); }
            catch (InvalidDataException) { continue; }
            SnapshotProtobuf.Read<Catalog>(SnapshotProtobuf.Write(copy, registry), registry);
        }
        Console.WriteLine("C# verified shared wire primitives, collections, external codecs, limits and 1000 mutations.");
    }

    private static void CheckVectors(string path)
    {
        foreach (var row in JsonSerializer.Deserialize<string[][]>(File.ReadAllText(path))!)
        {
            string value = row[1];
            long number = row[0] == "utf8" ? 0 : long.Parse(value, CultureInfo.InvariantCulture);
            var output = new ProtobufWire.Output(100, 1);
            switch (row[0])
            {
                case "varint": output.UInt(unchecked((ulong)number)); break;
                case "zigzag": output.Zigzag(number); break;
                case "fixed32": output.Word((uint)number); break;
                case "fixed64": output.Wide(unchecked((ulong)number)); break;
                case "utf8": output.Text(value); break;
                default: throw new InvalidDataException(row[0]);
            }
            Check(Convert.ToHexStringLower(output.ToArray()) == row[2], "wire bytes for " + row[0]);
            var input = new ProtobufWire.Input(output.ToArray(), 1);
            bool decoded = row[0] switch
            {
                "varint" => unchecked((long)input.UInt()) == number,
                "zigzag" => input.Zigzag() == number,
                "fixed32" => input.Word() == number,
                "fixed64" => unchecked((long)input.Wide()) == number,
                "utf8" => input.Text() == value,
                _ => false,
            };
            Check(decoded && !input.More, "wire decoding for " + row[0]);
        }
    }
}

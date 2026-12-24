using Demo.Stock;
using Mihosoft.Vmf.Runtime;
using Plant = Probe.Plant;

if (args[0] == "--segments")
{
    Segments.Run(args[1], args[2]);
    return;
}

if (args[0] == "--encode")
{
    for (int i = 1; i < args.Length; i += 2)
    {
        var bytes = JournalProtobuf.Write(JournalJson.Read(File.ReadAllText(args[i])));
        File.WriteAllBytes(args[i + 1], bytes);
        File.WriteAllText(args[i + 1] + ".json", JournalJson.Write(JournalProtobuf.Read(bytes)));
    }
    return;
}

if (args[0] == "--replay")
{
    var registry = Plant.ModelSnapshot.Registry;
    var checkpoint = SnapshotProtobuf.Read<Plant.Panel>(File.ReadAllBytes(args[1]), registry);
    var binding = Plant.ModelSnapshot.CreateJournalBinding("Panel").WithWirePropertyNames();
    var journal = args[4].EndsWith(".pb", StringComparison.Ordinal)
        ? JournalProtobuf.Read(File.ReadAllBytes(args[4]))
        : JournalJson.Read(File.ReadAllText(args[4]));
    var result = JournalReplayer.Replay(checkpoint, binding, args[2], long.Parse(args[3]), journal, registry);
    File.WriteAllBytes(args[5], SnapshotProtobuf.Write(result, registry));
    if (args.Length > 6) File.WriteAllText(args[6], Plant.ModelSnapshot.Write(result));
    return;
}

foreach (var path in args.Skip(1))
{
    var name = Path.GetFileName(path);
    var reject = name.StartsWith("reject-", StringComparison.Ordinal);
    Inventory stock;
    try
    {
        stock = SnapshotProtobuf.Read<Inventory>(File.ReadAllBytes(path), ModelSnapshot.Registry);
    }
    catch (InvalidDataException ex) when (reject && ex.Message.Contains("variant 3"))
    {
        continue;
    }
    if (reject || stock.Selected == null || !ReferenceEquals(stock.Selected, stock.Items[0]))
        throw new InvalidDataException(path);
    stock.Count++;
    File.WriteAllBytes(Path.Combine(args[0], name), SnapshotProtobuf.Write(stock, ModelSnapshot.Registry));
}

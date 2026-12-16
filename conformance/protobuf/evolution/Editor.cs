using Demo.Stock;
using Mihosoft.Vmf.Runtime;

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

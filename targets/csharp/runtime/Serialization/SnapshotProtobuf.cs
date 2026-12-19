using System.Buffers;
using System.Globalization;
using System.Text.Json;

namespace Mihosoft.Vmf.Runtime;

/// <summary>Generated message layout. Type IDs are scoped to one model package.</summary>
public sealed record ProtobufType(int Number, string Layout)
{
    internal bool Variant => Layout.StartsWith("variant", StringComparison.Ordinal);
    internal bool Synthetic => Layout.EndsWith("/synthetic", StringComparison.Ordinal);
}

/// <summary>Generated field number and wire signature for a concrete VMF snapshot type.</summary>
public sealed class ProtobufField
{
    public ProtobufField(int number, string signature)
    {
        Number = number;
        Signature = signature;
        var parts = signature.Split('/');
        Key = parts[0] == "map" ? parts[1] : null;
        Kind = parts[Key == null ? 1 : 2];
        NullableElements = parts[0] == "nullable";
        Clearable = parts.Contains("clear");
        if (Kind.StartsWith("enum:", StringComparison.Ordinal))
        {
            Codes = parts[^1].Split(',').Select(pair => pair.Split('='))
                .ToDictionary(pair => pair[0], pair => int.Parse(pair[1], CultureInfo.InvariantCulture));
            Names = Codes.ToDictionary(pair => pair.Value, pair => pair.Key);
        }
    }

    public int Number { get; }
    public string Signature { get; }
    internal string? Key { get; }
    internal string Kind { get; }
    internal bool NullableElements { get; }
    internal bool Clearable { get; }
    internal Dictionary<string, int>? Codes { get; }
    internal Dictionary<int, string>? Names { get; }

    internal void CheckEnum(SnapshotProperty property)
    {
        if (Names == null) return;
        var type = Nullable.GetUnderlyingType(property.ValueType) ?? property.ValueType;
        if (!type.IsEnum || !Enum.GetNames(type).ToHashSet().SetEquals(Codes!.Keys))
            throw new InvalidOperationException($"Enum table mismatch for {type}.");
    }
}

/// <summary>Direct Protobuf snapshots for generated VMF models with a wire lock.</summary>
public static class SnapshotProtobuf
{
    public const int DefaultMaxBytes = 16 * 1024 * 1024;
    public const int DefaultMaxDepth = 100;

    public static byte[] Write(object root, SnapshotRegistry registry, ReferenceMode references = ReferenceMode.Ids,
        int maxBytes = DefaultMaxBytes, int maxDepth = DefaultMaxDepth)
    {
        ArgumentNullException.ThrowIfNull(root);
        var value = registry.ModelIdentity(root);
        return WriteAs(value, value.GetType(), registry, references, maxBytes, maxDepth);
    }

    public static byte[] WriteAs(object root, Type declared, SnapshotRegistry registry, ReferenceMode references = ReferenceMode.Ids,
        int maxBytes = DefaultMaxBytes, int maxDepth = DefaultMaxDepth)
    {
        var output = new ArrayBufferWriter<byte>();
        WriteTo(output, root, declared, registry, references, maxBytes, maxDepth);
        return output.WrittenSpan.ToArray();
    }

    /// <summary>Writes one declared root directly to a buffer writer. Discard partial output on failure.</summary>
    public static void WriteTo(IBufferWriter<byte> destination, object root, Type declared, SnapshotRegistry registry,
        ReferenceMode references = ReferenceMode.Ids, int maxBytes = DefaultMaxBytes, int maxDepth = DefaultMaxDepth)
    {
        ArgumentNullException.ThrowIfNull(destination);
        ArgumentNullException.ThrowIfNull(root);
        ArgumentNullException.ThrowIfNull(declared);
        ArgumentNullException.ThrowIfNull(registry);
        Validate(references, maxBytes, maxDepth);
        object value = registry.ModelIdentity(root);
        if (!declared.IsInstanceOfType(value)) throw new ArgumentException("Incompatible Protobuf root type.");
        SnapshotJson.WriteProtobuf(value, declared, registry, references, new(maxBytes, maxDepth, destination));
    }

    public static T Read<T>(ReadOnlyMemory<byte> data, SnapshotRegistry registry, ReferenceMode references = ReferenceMode.Ids,
        int maxBytes = DefaultMaxBytes, int maxDepth = DefaultMaxDepth) where T : class =>
        (T)Read(data, typeof(T), registry, references, maxBytes, maxDepth);

    public static object Read(ReadOnlyMemory<byte> data, Type declared, SnapshotRegistry registry,
        ReferenceMode references = ReferenceMode.Ids, int maxBytes = DefaultMaxBytes, int maxDepth = DefaultMaxDepth)
    {
        Validate(references, maxBytes, maxDepth);
        if (data.Length > maxBytes) throw new InvalidDataException("Protobuf size limit exceeded.");
        try
        {
            return SnapshotJson.ReadProtobuf(data, declared, registry, references, maxDepth);
        }
        catch (Exception ex) when (ex is OverflowException or FormatException or JsonException or ArgumentException)
        {
            throw new InvalidDataException("Invalid Protobuf snapshot.", ex);
        }
    }

    private static void Validate(ReferenceMode mode, int size, int depth)
    {
        if (!Enum.IsDefined(mode)) throw new ArgumentOutOfRangeException(nameof(mode));
        if (size <= 0) throw new ArgumentOutOfRangeException(nameof(size));
        if (depth is <= 0 or > 256) throw new ArgumentOutOfRangeException(nameof(depth));
    }
}

// Reuse the native snapshot construction and graph capture paths. No JSON document is created.
public static partial class SnapshotJson
{
    internal static void WriteProtobuf(object root, Type declared, SnapshotRegistry registry, ReferenceMode mode,
        ProtobufWire.Output output) => new SnapshotWriter(registry, mode == ReferenceMode.Ids ? Profile.References
            : Profile.TypedValues, mode).Encode(root, declared, output);

    internal static object ReadProtobuf(ReadOnlyMemory<byte> data, Type declared, SnapshotRegistry registry,
        ReferenceMode mode, int depth) =>
        new SnapshotReader(registry, Profile.References).Decode(new(data, depth), declared, mode);

    private static ProtobufType Layout(SnapshotType type) => type.Protobuf
        ?? throw new InvalidOperationException($"Regenerate {type.WireName} with vmf-wire.lock.");

    private static ProtobufField FieldPlan(SnapshotProperty property) => property.Protobuf
        ?? throw new InvalidOperationException($"No locked tag for {property.ModelName}.");

    private static bool VariantRoot(SnapshotRegistry registry, Type declared) =>
        declared.IsInterface || Layout(registry.TypeForClass(declared, "$")).Variant;
}

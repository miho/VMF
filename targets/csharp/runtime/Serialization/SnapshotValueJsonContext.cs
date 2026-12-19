using System.Text.Json.Serialization;

namespace Mihosoft.Vmf.Runtime;

// The closed vmf.Value tree passed to external codecs. Do not reflect over arbitrary host types.
[JsonSerializable(typeof(object))]
[JsonSerializable(typeof(string))]
[JsonSerializable(typeof(bool))]
[JsonSerializable(typeof(long))]
[JsonSerializable(typeof(double))]
[JsonSerializable(typeof(List<object>))]
[JsonSerializable(typeof(Dictionary<string, object>))]
[JsonSerializable(typeof(EnumSchema))]
internal partial class SnapshotValueJsonContext : JsonSerializerContext;

internal sealed record EnumSchema(
    [property: JsonPropertyName("type")] string Type,
    [property: JsonPropertyName("enum")] string[] Names);

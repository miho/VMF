namespace Mihosoft.Vmf.Runtime;

/// <summary>Reads and writes VMF model snapshots as Jackson-compatible YAML documents.</summary>
public static class SnapshotYaml
{
    public static string Write(object root, SnapshotRegistry registry)
    {
        ArgumentNullException.ThrowIfNull(root);
        return Write(root, root.GetType(), registry);
    }

    public static string Write(object root, Type rootType, SnapshotRegistry registry) =>
        YamlWire.Encode(() => SnapshotJson.WriteFormat(root, rootType, registry, SnapshotJson.Profile.References,
            ReferenceMode.Ids, SnapshotJson.YamlFormat));

    public static T Read<T>(string yaml, SnapshotRegistry registry) where T : class =>
        YamlWire.Decode(yaml, json => SnapshotJson.ReadFormat<T>(json, registry, SnapshotJson.Profile.References,
            SnapshotJson.YamlFormat));

    public static string WriteWithoutReferences(object root, SnapshotRegistry registry) =>
        WriteWithoutReferences(root, registry, ReferenceMode.Reject);

    public static string WriteWithoutReferences(object root, Type rootType, SnapshotRegistry registry) =>
        WriteWithoutReferences(root, rootType, registry, ReferenceMode.Reject);

    public static string WriteWithoutReferences(object root, SnapshotRegistry registry, ReferenceMode references)
    {
        ArgumentNullException.ThrowIfNull(root);
        return WriteWithoutReferences(root, root.GetType(), registry, references);
    }

    public static string WriteWithoutReferences(object root, Type rootType, SnapshotRegistry registry,
        ReferenceMode references) =>
        YamlWire.Encode(() => SnapshotJson.WriteFormat(root, rootType, registry, SnapshotJson.Profile.TypedValues,
            references, SnapshotJson.YamlFormat));

    public static T ReadWithoutReferences<T>(string yaml, SnapshotRegistry registry) where T : class =>
        YamlWire.Decode(yaml, json => SnapshotJson.ReadFormat<T>(json, registry, SnapshotJson.Profile.TypedValues,
            SnapshotJson.YamlFormat));

    public static string WritePlain<T>(T root, SnapshotRegistry registry) where T : class =>
        WritePlain(root, typeof(T), registry, ReferenceMode.Reject);

    public static string WritePlain(object root, Type rootType, SnapshotRegistry registry) =>
        WritePlain(root, rootType, registry, ReferenceMode.Reject);

    public static string WritePlain<T>(T root, SnapshotRegistry registry, ReferenceMode references) where T : class =>
        WritePlain(root, typeof(T), registry, references);

    public static string WritePlain(object root, Type rootType, SnapshotRegistry registry, ReferenceMode references) =>
        YamlWire.Encode(() => SnapshotJson.WriteFormat(root, rootType, registry, SnapshotJson.Profile.Plain,
            references, SnapshotJson.YamlFormat));

    public static T ReadPlain<T>(string yaml, SnapshotRegistry registry) where T : class =>
        YamlWire.Decode(yaml, json => SnapshotJson.ReadFormat<T>(json, registry, SnapshotJson.Profile.Plain,
            SnapshotJson.YamlFormat));
}

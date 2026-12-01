using System.Diagnostics.CodeAnalysis;
using System.Text.Json;

namespace Mihosoft.Vmf.Runtime;

/// <summary>An allowlist of concrete model types, factories, and optional wire aliases.</summary>
public sealed partial class SnapshotRegistry
{
    private readonly Dictionary<string, SnapshotType> typesByName = new(StringComparer.Ordinal);
    private readonly Dictionary<Type, SnapshotType> typesByClass = new();
    private readonly Dictionary<string, string> outputAliases = new(StringComparer.Ordinal);
    private readonly Dictionary<string, Dictionary<string, SnapshotType>> formatTypesByName = new(StringComparer.Ordinal);
    private readonly Dictionary<string, Dictionary<string, string>> formatOutputAliases = new(StringComparer.Ordinal);
    private readonly Func<object?, object?>? resolveReadOnly;
    internal bool HasReferenceCollectionDefaults { get; }
    internal bool HasUntypedObjectValues { get; }
    internal bool HasOmittedPlainMapDefaults { get; }
    internal bool HasExternalValueProperties { get; }
    internal bool HasImmutableTypes { get; }
    internal ModelReflectionRegistry? NativeReflection { get; set; }

    public SnapshotRegistry(IEnumerable<SnapshotType> types, IReadOnlyDictionary<string, string>? aliases = null)
        : this(types, aliases, null)
    {
    }

    public SnapshotRegistry(IEnumerable<SnapshotType> types, IReadOnlyDictionary<string, string>? aliases,
        Func<object?, object?>? resolveReadOnly)
        : this(types, aliases, resolveReadOnly, ExternalSnapshotCodecs.Empty)
    {
    }

    private SnapshotRegistry(IEnumerable<SnapshotType> types, IReadOnlyDictionary<string, string>? aliases,
        Func<object?, object?>? resolveReadOnly, ExternalSnapshotCodecs externalValues,
        bool includeFormatAliases = true)
    {
        ArgumentNullException.ThrowIfNull(types);
        this.resolveReadOnly = resolveReadOnly;
        ExternalValues = externalValues;
        foreach (var type in types)
        {
            if (!typesByName.TryAdd(type.WireName, type) || !typesByClass.TryAdd(type.RuntimeType, type))
            {
                throw new ArgumentException($"Duplicate registered VMF snapshot type '{type.WireName}'.", nameof(types));
            }
        }
        HasReferenceCollectionDefaults = typesByClass.Values.Any(type => type.Properties.Any(ReferenceCollectionDefaults.IsBound));
        HasUntypedObjectValues = typesByClass.Values.Any(type => type.Properties.Any(property => property.IsUntypedObject));
        HasOmittedPlainMapDefaults = typesByClass.Values.Any(type => type.Properties.Any(property => property.HasOmittedPlainMapDefault));
        HasExternalValueProperties = typesByClass.Values.Any(type => type.Properties.Any(property => property.ExternalType is not null));
        HasImmutableTypes = typesByClass.Values.Any(type => type.IsImmutable);

        if (aliases is not null)
        {
            foreach (var (alias, typeName) in aliases)
            {
                RegisterAlias(alias, typeName, allowMultipleNames: false);
            }
        }
        if (includeFormatAliases)
        {
            RegisterFormatAliases();
        }
    }

    private void RegisterFormatAliases()
    {
        var formats = new HashSet<string>(StringComparer.Ordinal);
        foreach (var type in typesByClass.Values)
        {
            if (type.FormatWireNames is null) continue;
            foreach (var format in type.FormatWireNames.Keys)
            {
                ArgumentException.ThrowIfNullOrWhiteSpace(format);
                formats.Add(format);
            }
        }
        foreach (var format in formats)
        {
            var byName = new Dictionary<string, SnapshotType>(StringComparer.Ordinal);
            var outputs = new Dictionary<string, string>(StringComparer.Ordinal);
            var effectiveNames = new Dictionary<string, SnapshotType>(StringComparer.Ordinal);
            foreach (var type in typesByClass.Values)
            {
                string effective = type.FormatWireNames is not null
                    && type.FormatWireNames.TryGetValue(format, out var custom)
                    ? custom
                    : outputAliases.GetValueOrDefault(type.WireName, type.WireName);
                ArgumentException.ThrowIfNullOrWhiteSpace(effective);
                if (typesByClass.Values.Any(other => !ReferenceEquals(other, type) && other.WireName == effective))
                {
                    throw new ArgumentException($"Conflicting snapshot wire type '{effective}' for format '{format}'.");
                }
                if (!effectiveNames.TryAdd(effective, type))
                {
                    throw new ArgumentException($"Duplicate snapshot wire type '{effective}' for format '{format}'.");
                }
                if (type.FormatWireNames is not null && type.FormatWireNames.TryGetValue(format, out var explicitAlias))
                {
                    outputs[type.WireName] = explicitAlias;
                    byName[explicitAlias] = type;
                }
            }
            formatTypesByName[format] = byName;
            formatOutputAliases[format] = outputs;
        }
    }

    private void RegisterAlias(string alias, string typeName, bool allowMultipleNames)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(alias);
        ArgumentException.ThrowIfNullOrWhiteSpace(typeName);
        if (!typesByName.TryGetValue(typeName, out var type) || type.WireName != typeName)
        {
            throw new ArgumentException($"Unknown snapshot type '{typeName}' for alias '{alias}'.", "aliases");
        }
        if (alias == typeName) return;

        string conflict = $"Conflicting snapshot type alias '{alias}' for '{typeName}'.";
        if (!typesByName.TryAdd(alias, type)
            && (!allowMultipleNames || !MatchesName(type, alias)))
        {
            throw new ArgumentException(conflict, "aliases");
        }
        if (allowMultipleNames) outputAliases[typeName] = alias;
        else if (!outputAliases.TryAdd(typeName, alias))
        {
            throw new ArgumentException(conflict, "aliases");
        }
    }

    internal SnapshotType TypeForClass(Type runtimeType, string path)
    {
        if (TryTypeForClass(runtimeType, out var type))
        {
            return type;
        }

        throw new JsonException($"Unregistered VMF snapshot CLR type '{runtimeType}' at {path}.");
    }

    internal bool TryTypeForClass(Type runtimeType, [NotNullWhen(true)] out SnapshotType? type) =>
        typesByClass.TryGetValue(runtimeType, out type);

    internal object ModelIdentity(object value) => resolveReadOnly?.Invoke(value) ?? value;

    internal SnapshotType TypeForName(string wireName, Type expectedType, string path, string? format = null)
    {
        SnapshotType? type = null;
        if (!string.IsNullOrEmpty(format) && formatTypesByName.TryGetValue(format, out var formatMap))
        {
            formatMap.TryGetValue(wireName, out type);
        }
        if (type is null && !typesByName.TryGetValue(wireName, out type))
        {
            throw new JsonException($"Unregistered VMF snapshot type '{wireName}' at {path}.");
        }

        if (!expectedType.IsAssignableFrom(type.RuntimeType))
        {
            throw new JsonException($"VMF snapshot type '{wireName}' is not compatible with '{expectedType}' at {path}.");
        }

        return type;
    }

    internal string OutputName(SnapshotType type, string? format = null)
    {
        if (!string.IsNullOrEmpty(format)
            && formatOutputAliases.TryGetValue(format, out var formatMap)
            && formatMap.TryGetValue(type.WireName, out var formatAlias))
        {
            return formatAlias;
        }
        return outputAliases.GetValueOrDefault(type.WireName, type.WireName);
    }

    internal string? ExplicitFormatOutputName(SnapshotType type, string format) =>
        !string.IsNullOrEmpty(format)
        && formatOutputAliases.TryGetValue(format, out var formatMap)
        && formatMap.TryGetValue(type.WireName, out var formatAlias)
            ? formatAlias
            : null;

    internal string[] AcceptedNames(SnapshotType type, string? format = null)
    {
        string preferred = OutputName(type, format);
        var names = new List<string> { preferred };
        if (preferred != type.WireName)
        {
            names.Add(type.WireName);
        }
        var extras = new SortedSet<string>(StringComparer.Ordinal);
        if (!string.IsNullOrEmpty(format) && formatTypesByName.TryGetValue(format, out var formatMap))
        {
            foreach (var entry in formatMap)
            {
                if (ReferenceEquals(entry.Value, type) && entry.Key != preferred && entry.Key != type.WireName)
                {
                    extras.Add(entry.Key);
                }
            }
        }
        foreach (var entry in typesByName)
        {
            if (ReferenceEquals(entry.Value, type) && entry.Key != preferred && entry.Key != type.WireName)
            {
                if (string.IsNullOrEmpty(format) || !formatTypesByName.TryGetValue(format, out var fm) || !fm.ContainsKey(entry.Key))
                {
                    extras.Add(entry.Key);
                }
            }
        }
        names.AddRange(extras);
        return names.ToArray();
    }

    internal bool MatchesName(SnapshotType type, string name, string? format = null)
    {
        if (!string.IsNullOrEmpty(format)
            && formatTypesByName.TryGetValue(format, out var formatMap)
            && formatMap.TryGetValue(name, out var formatRegistered))
        {
            return ReferenceEquals(type, formatRegistered);
        }
        return typesByName.TryGetValue(name, out var registered) && ReferenceEquals(type, registered);
    }

    internal IEnumerable<SnapshotType> Types => typesByClass.Values;

    internal ExternalSnapshotCodecs ExternalValues { get; }

    /// <summary>Returns a registry with additional application-local aliases for its registered model types.</summary>
    /// <remarks>Keys are read aliases. The last supplied alias for each qualified type is preferred when writing.
    /// Existing aliases remain readable. A registered name cannot be reassigned to another type.</remarks>
    public SnapshotRegistry WithTypeAliases(IReadOnlyDictionary<string, string> aliases)
    {
        ArgumentNullException.ThrowIfNull(aliases);
        var copy = CopyWithCodecs(ExternalValues);
        foreach (var (alias, typeName) in aliases)
        {
            copy.RegisterAlias(alias, typeName, allowMultipleNames: true);
        }
        return copy;
    }

    /// <summary>Returns a registry using the given application-local external value codecs.</summary>
    public SnapshotRegistry WithExternalValueCodecs(ExternalSnapshotCodecs codecs)
    {
        ArgumentNullException.ThrowIfNull(codecs);
        return CopyWithCodecs(codecs);
    }

    private SnapshotRegistry CopyWithCodecs(ExternalSnapshotCodecs codecs)
    {
        var copy = new SnapshotRegistry(Types, aliases: null, resolveReadOnly, codecs, includeFormatAliases: false)
        {
            NativeReflection = NativeReflection
        };
        foreach (var (name, type) in typesByName)
        {
            if (name != type.WireName) copy.typesByName.Add(name, type);
        }
        foreach (var (name, alias) in outputAliases) copy.outputAliases.Add(name, alias);
        foreach (var (format, map) in formatTypesByName)
        {
            copy.formatTypesByName[format] = new Dictionary<string, SnapshotType>(map, StringComparer.Ordinal);
        }
        foreach (var (format, map) in formatOutputAliases)
        {
            copy.formatOutputAliases[format] = new Dictionary<string, string>(map, StringComparer.Ordinal);
        }
        return copy;
    }

    internal bool IsImmutableModelType(Type declaredType)
    {
        bool found = false;
        foreach (var type in typesByClass.Values)
        {
            if (declaredType.IsAssignableFrom(type.RuntimeType))
            {
                if (!type.IsImmutable)
                {
                    return false;
                }
                found = true;
            }
        }
        return found;
    }
}

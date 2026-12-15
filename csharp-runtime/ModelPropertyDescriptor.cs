namespace Mihosoft.Vmf.Runtime;

/// <summary>One generated, unbound property. The descriptor owns no instance or subscription.</summary>
public class ModelPropertyDescriptor<TOwner, TValue> where TOwner : class
{
    private readonly Func<TOwner, TValue> get;
    private protected readonly ModelReflectionRegistry Registry;
    private readonly Type? viewOf;
    private protected bool Project => viewOf is not null;

    public ModelPropertyDescriptor(ModelReflectionRegistry registry, ModelFieldMetadata metadata, Func<TOwner, TValue> get,
        Type? viewOf = null)
    {
        Registry = registry;
        Metadata = metadata;
        this.get = get;
        this.viewOf = viewOf;
        DeclarationId = metadata.DeclaringType + "." + metadata.Name;
    }

    public ModelFieldMetadata Metadata { get; }
    public string Name => Metadata.Name;
    public string DeclaringType => Metadata.DeclaringType;
    public string DeclarationId { get; }
    public string? WireName => Metadata.WireName;

    public TValue Get(TOwner owner) => get(CheckedOwner(owner));

    /// <summary>Binds to the effective declaration on the supplied instance or read-only view.</summary>
    public ModelProperty Property(TOwner owner) =>
        Registry.Reflect(Project ? Registry.ProjectReadOnly(CheckedOwner(owner)) : owner).FindProperty(Name)!;

    // Test the generated owner contract too. A base descriptor covers a narrowed
    // declaration, while unrelated classes can have the same logical field name.
    public bool Matches(ModelChange change) => change.PropertyName == Name && Accepts(change.Source);
    public bool Matches(ReadOnlyModelChange change) => change.PropertyName == Name && Accepts(change.Source);

    /// <summary>Selects occurrences of this property from a reference scan or index, on either view.</summary>
    public bool Matches(ModelReferenceUsage usage) => usage.Property.Name == Name && Accepts(usage.Owner);

    // A covariant view can expose only the bound of its underlying type parameter.
    // Match the exact closed mutable contract before projecting a change.
    private bool Accepts(object source) =>
        (viewOf ?? typeof(TOwner)).IsInstanceOfType(Registry.DescriptorOwner(source));

    private protected TOwner CheckedOwner(TOwner owner) => !Project || Accepts(owner)
        ? owner : throw new ArgumentException($"Expected a view of '{viewOf}'.", nameof(owner));
}

public sealed partial class ModelReflectionRegistry
{
    internal object DescriptorOwner(object input) => unwrapView?.Invoke(input) ?? input;
}

/// <summary>Scalar change with typed owner and payloads, including projected model references.</summary>
public sealed record ModelValueChange<TOwner, TValue>(TOwner Source, string PropertyName, TValue OldValue, TValue NewValue);

/// <summary>One slot, set member or map entry in a typed collection change.</summary>
public readonly record struct ModelDeltaEntry<TItem, TKey>(TItem Value, int? Index, TKey? Key);

/// <summary>The removed and added occurrences of one committed collection edit.</summary>
public sealed record ModelDelta<TOwner, TItem, TKey>(TOwner Source, string PropertyName,
    IReadOnlyList<ModelDeltaEntry<TItem, TKey>> Removed, IReadOnlyList<ModelDeltaEntry<TItem, TKey>> Added);

/// <summary>Subscribes through VMF model observation. Recursive observation follows containment.</summary>
public abstract class ObservableModelProperty<TOwner, TValue, TRoot, TChange> : ModelPropertyDescriptor<TOwner, TValue>
    where TOwner : class where TRoot : class
{
    private protected ObservableModelProperty(ModelReflectionRegistry registry, ModelFieldMetadata metadata,
        Func<TOwner, TValue> get, Type? viewOf) : base(registry, metadata, get, viewOf) { }

    public IDisposable Observe(TOwner owner, Action<TChange> listener) =>
        Subscribe(CheckedOwner(owner), listener, ModelChangeScope.Local);

    public IDisposable ObserveRecursive(TRoot root, Action<TChange> listener) =>
        Subscribe(root, listener, ModelChangeScope.Recursive);

    private IDisposable Subscribe(object owner, Action<TChange> listener, ModelChangeScope scope)
    {
        ArgumentNullException.ThrowIfNull(listener);
        // Read-only VMF streams are local. For recursive view observation follow
        // the underlying graph, projecting both the source and each payload.
        var binding = Registry.BindForValidation(owner);
        if (!Project && binding.IsReadOnly) throw new ArgumentException("Expected a writable model.", nameof(owner));
        return ModelChanges.For(binding.Identity).AddPropertyListener(Name, change =>
        {
            if (Matches(change)) listener(Convert(change));
        }, scope);
    }

    private protected TOwner Source(ModelChange change) =>
        (TOwner)(Project ? Registry.ProjectReadOnly(change.Source) : change.Source);

    private protected T Value<T>(object? value, bool model) =>
        (T)(Project ? Registry.ProjectNotificationValue(value, model) : value)!;

    private protected abstract TChange Convert(ModelChange change);
}

/// <summary>An observable single-valued property, including getter-only declarations.</summary>
public class ModelValueProperty<TOwner, TValue, TRoot>(
    ModelReflectionRegistry registry, ModelFieldMetadata metadata, Func<TOwner, TValue> get, Type? viewOf = null)
    : ObservableModelProperty<TOwner, TValue, TRoot, ModelValueChange<TOwner, TValue>>(registry, metadata, get, viewOf)
    where TOwner : class where TRoot : class
{
    private protected override ModelValueChange<TOwner, TValue> Convert(ModelChange change) =>
        new(Source(change), Name, Value<TValue>(change.OldValue, change.IsModelReference),
            Value<TValue>(change.NewValue, change.IsModelReference));
}

/// <summary>A writable, single-valued property routed through its generated setter.</summary>
public sealed class WritableModelProperty<TOwner, TValue>(
    ModelReflectionRegistry registry, ModelFieldMetadata metadata, Func<TOwner, TValue> get, Action<TOwner, TValue> set)
    : ModelValueProperty<TOwner, TValue, IModelLinkAccess>(registry, metadata, get) where TOwner : class
{
    public void Set(TOwner owner, TValue value) => set(owner, value);
}

/// <summary>A live collection getter and typed deltas. Only the collection can mutate its contents.</summary>
public sealed class ModelCollectionProperty<TOwner, TCollection, TItem, TKey, TRoot>(
    ModelReflectionRegistry registry, ModelFieldMetadata metadata, Func<TOwner, TCollection> get, Type? viewOf = null)
    : ObservableModelProperty<TOwner, TCollection, TRoot, ModelDelta<TOwner, TItem, TKey>>(registry, metadata, get, viewOf)
    where TOwner : class where TRoot : class
{
    private protected override ModelDelta<TOwner, TItem, TKey> Convert(ModelChange change)
    {
        var edit = (ModelCollectionChange)change;
        return new(Source(edit), Name, Entries(edit.Removed), Entries(edit.Added));

        IReadOnlyList<ModelDeltaEntry<TItem, TKey>> Entries(IReadOnlyList<ModelCollectionEntry> entries)
        {
            if (entries.Count == 0) return Array.Empty<ModelDeltaEntry<TItem, TKey>>();
            var result = new ModelDeltaEntry<TItem, TKey>[entries.Count];
            for (int i = 0; i < entries.Count; i++)
            {
                var entry = entries[i];
                result[i] = new(Value<TItem>(entry.Value, change.IsModelReference), entry.Index,
                    entry.Key is null ? default : Value<TKey>(entry.Key, false));
            }
            return Array.AsReadOnly(result);
        }
    }
}

using System.Collections.Specialized;
using System.ComponentModel;
using System.Runtime.CompilerServices;

namespace Mihosoft.Vmf.Runtime;

/// <summary>Native .NET notifications for VMF's ordered collections and their live views.</summary>
public abstract class ObservableModelList<T> : INotifyCollectionChanged, INotifyPropertyChanged
{
    // Keep unbound models free of subscriptions, delegates and additional instance fields.
    private static readonly ConditionalWeakTable<ObservableModelList<T>, Binding> Active = new();
    private static readonly PropertyChangedEventArgs CountChanged = new("Count");
    private static readonly PropertyChangedEventArgs IndexerChanged = new("Item[]");
    private static readonly NotifyCollectionChangedEventArgs Reset = new(NotifyCollectionChangedAction.Reset);

    private protected ObservableModelList() { }

    internal abstract IDisposable SubscribeBinding(Action<ModelListListeners<T>.ListEdit> publish);

    internal static IDisposable SubscribeProjection<TSource>(IReadOnlyList<TSource> source, Func<TSource, T> view,
        Action<ModelListListeners<T>.ListEdit> publish)
    {
        if (source is ObservableModelList<TSource> list)
            return list.SubscribeBinding(edit => publish(edit.Project(view)));
        return source.AddListener(change =>
            publish(new ModelListListeners<TSource>.ListEdit(change.Removed, change.Added).Project(view)));
    }

    internal virtual bool SameItem(T first, T second) => ReferenceEquals(first, second);
    internal virtual object? EventItem(T item) => item;

    /// <summary>Reports a single indexed edit or Reset for a multi-item change.</summary>
    public event NotifyCollectionChangedEventHandler? CollectionChanged
    {
        add { if (value is not null) Update(collection: value, add: true); }
        remove { if (value is not null) Update(collection: value, add: false); }
    }

    /// <summary>Reports Count when the size changes, then Item[] for every observable edit.</summary>
    public event PropertyChangedEventHandler? PropertyChanged
    {
        add { if (value is not null) Update(property: value, add: true); }
        remove { if (value is not null) Update(property: value, add: false); }
    }

    private void Update(bool add, NotifyCollectionChangedEventHandler? collection = null,
        PropertyChangedEventHandler? property = null)
    {
        lock (Active)
        {
            if (!Active.TryGetValue(this, out var binding))
            {
                if (!add) return;
                binding = new Binding(this);
                binding.Subscription = SubscribeBinding(binding.Publish);
                Active.Add(this, binding);
            }
            if (add)
            {
                binding.Collection += collection;
                binding.Property += property;
            }
            else
            {
                binding.Collection -= collection;
                binding.Property -= property;
                if (binding.Collection is not null || binding.Property is not null) return;
                Active.Remove(this);
                binding.Subscription!.Dispose();
            }
        }
    }

    private sealed class Binding(ObservableModelList<T> sender)
    {
        internal IDisposable? Subscription;
        internal NotifyCollectionChangedEventHandler? Collection;
        internal PropertyChangedEventHandler? Property;

        internal void Publish(ModelListListeners<T>.ListEdit edit)
        {
            var properties = Property;
            var collections = Collection;
            if (properties is null && collections is null) return;
            var before = edit.Removed;
            var after = edit.Added;
            if (before.Count == after.Count && Unchanged()) return;

            Exception? failure = null;
            if (properties is not null)
            {
                if (before.Count != after.Count) NotifyProperty(CountChanged);
                NotifyProperty(IndexerChanged);
            }
            if (collections is not null)
            {
                var args = Arguments();
                foreach (var handler in Delegate.EnumerateInvocationList(collections))
                {
                    try { handler(sender, args); }
                    catch (Exception error) { failure = ModelObserverFailures.Add(failure, error); }
                }
            }
            ModelObserverFailures.Rethrow(failure);

            void NotifyProperty(PropertyChangedEventArgs args)
            {
                foreach (var handler in Delegate.EnumerateInvocationList(properties))
                {
                    try { handler(sender, args); }
                    catch (Exception error) { failure = ModelObserverFailures.Add(failure, error); }
                }
            }

            bool Unchanged()
            {
                for (int i = 0; i < before.Count; i++)
                {
                    if (before[i].Index != after[i].Index || !sender.SameItem(before[i].Value, after[i].Value))
                        return false;
                }
                return true;
            }

            NotifyCollectionChangedEventArgs Arguments()
            {
                if (edit.MoveForward is { } forward)
                {
                    var from = forward ? before[0] : before[^1];
                    var to = forward ? after[^1] : after[0];
                    return new(NotifyCollectionChangedAction.Move, sender.EventItem(from.Value), to.Index, from.Index);
                }
                // WPF's collection view does not support range arguments.
                if (before.Count > 1 || after.Count > 1) return Reset;
                if (before.Count == 0)
                    return new(NotifyCollectionChangedAction.Add, sender.EventItem(after[0].Value), after[0].Index);
                if (after.Count == 0)
                    return new(NotifyCollectionChangedAction.Remove, sender.EventItem(before[0].Value), before[0].Index);
                return new(NotifyCollectionChangedAction.Replace, sender.EventItem(after[0].Value),
                    sender.EventItem(before[0].Value), before[0].Index);
            }
        }
    }
}

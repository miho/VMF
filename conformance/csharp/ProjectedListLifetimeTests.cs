using System.Runtime.CompilerServices;
using Eu.Mihosoft.Vmf.Conformance.Values;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public sealed class ProjectedListLifetimeTests
{

    [Fact]
    public void SubscriptionsKeepTheirProjectedSourceUntilDisposed()
    {
        var source = new CollectionProfile().Messages;
        var received = new List<string?>();
        var (projection, subscription) = CreateObservedWrapper(source, received);
        CollectUnreferencedObjects();
        Assert.True(IsAlive(projection));
        source.Add("while subscribed");
        subscription.Dispose();

        CollectUnreferencedObjects();
        Assert.False(IsAlive(projection));
        source.Add("after disposal");

        Assert.Equal(new[] { "while subscribed" }, received);
        GC.KeepAlive(source);
        GC.KeepAlive(subscription);
    }

    [MethodImpl(MethodImplOptions.NoInlining)]
    private static bool IsAlive(WeakReference<ReadOnlyList<string?, string?>> projection) =>
        projection.TryGetTarget(out _);

    [MethodImpl(MethodImplOptions.NoInlining)]
    private static (WeakReference<ReadOnlyList<string?, string?>>, IDisposable) CreateObservedWrapper(
        IReadOnlyList<string?> source, List<string?> received)
    {
        var projection = new ReadOnlyList<string?, string?>(source, static value => value);
        var subscription = projection.AddListener(edit => received.Add(Assert.Single(edit.Added).Value));
        return (new(projection), subscription);
    }

    private static void CollectUnreferencedObjects()
    {
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true);
        GC.WaitForPendingFinalizers();
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true);
    }
}

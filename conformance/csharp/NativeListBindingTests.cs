using System.Collections.Specialized;
using System.ComponentModel;
using Eu.Mihosoft.Vmf.Conformance.Opposites;
using Eu.Mihosoft.Vmf.Conformance.Values;
using Eu.Mihosoft.Vmf.Example.Workshops;
using Mihosoft.Vmf.Runtime;
using Xunit;
using static System.Collections.Specialized.NotifyCollectionChangedAction;
using Stock = Eu.Mihosoft.Vmftest.Referenceends;
using Values = Eu.Mihosoft.Vmf.Conformance.Values;

namespace Vmf.CSharp.Conformance;

public sealed class NativeListBindingTests
{
    [Fact]
    public void WorkshopNotifiesBothViewsOnTransferRemovalAndReplay()
    {
        var left = new Workshop();
        var right = new Workshop();
        var first = new Station { Name = "first" };
        var second = new Station { Name = "second" };
        left.Stations.Add(first);
        var mutable = Watch(left.Stations);
        var projected = Watch(left.AsReadOnly().Stations);
        var destination = Watch(right.AsReadOnly().Stations);
        Assert.False(left.Stations.Add(first));
        Assert.Throws<ArgumentException>(() => left.Stations.Insert(0, first));
        left.Stations[0] = first;
        left.Stations.Move(0, 0);
        Assert.Empty(mutable.Events);
        Assert.Empty(projected.Trace);

        left.Stations.Add(second);
        second.Workshop = right;
        left.VmfChanges.Start();
        left.Stations.Remove(first);
        left.VmfChanges.Stop();
        var removal = Assert.Single(left.VmfChanges.History);
        Assert.True(removal.Undo());
        Assert.True(removal.Redo());
        Check(mutable.Events, first, second);
        Check(projected.Events, first.AsReadOnly(), second.AsReadOnly());
        Assert.Equal(mutable.Trace, projected.Trace);
        Assert.Same(second.AsReadOnly(), Assert.Single(destination.Events).NewItems![0]);

        static void Check(List<NotifyCollectionChangedEventArgs> events, object first, object second)
        {
            Assert.Equal([Add, Remove, Remove, Add, Remove], events.Select(e => e.Action));
            Assert.Equal([1, 1, 0, 0, 0], events.Select(e => Math.Max(e.OldStartingIndex, e.NewStartingIndex)));
            Assert.Same(second, events[0].NewItems![0]);
            Assert.Same(second, events[1].OldItems![0]);
            Assert.Same(first, events[2].OldItems![0]);
            Assert.Same(first, events[3].NewItems![0]);
            Assert.Same(first, events[4].OldItems![0]);
        }
    }

    [Fact]
    public void DirectOrderedSetObserversKeepTheirIndexedPayloadAlongsideBindings()
    {
        var owner = new Workshop();
        var child = new Station();
        var output = Watch(owner.Stations);
        var raw = new List<ModelListChange<Station>>();
        var views = new List<ModelListChange<IReadOnlyStation>>();
        using var watch = owner.Stations.AddListener(raw.Add);
        using var view = owner.AsReadOnly().Stations.AddListener(views.Add);
        owner.Stations.AddRange([child, new Station()]);
        Assert.Equal(Reset, Assert.Single(output.Events).Action);
        Assert.Same(child, Assert.Single(raw).Added[0].Value);
        Assert.Same(child.AsReadOnly(), Assert.Single(views).Added[0].Value);

        var endpoint = new Endpoint();
        var events = new List<ModelListChange<IReadOnlyEndpoint>>();
        using var watchLinks = endpoint.AsReadOnly().Links.AddListener(events.Add);
        var member = new Endpoint();
        member.Panels.Add(endpoint);
        Assert.Same(member.AsReadOnly(), Assert.Single(events).Added[0].Value);
    }

    [Fact]
    public void NativeCallbacksCanReenterWithoutReversingHistory()
    {
        var owner = new Workshop();
        var first = new Station();
        var second = new Station();
        owner.Stations.CollectionChanged += (_, e) =>
        {
            if (e.Action == Add && ReferenceEquals(e.NewItems![0], first)) owner.Stations.Add(second);
        };
        owner.VmfChanges.Start();
        owner.Stations.Add(first);
        owner.VmfChanges.Stop();
        var history = owner.VmfChanges.History;
        Assert.Equal(2, history.Count);
        Assert.Same(first, Assert.IsType<ModelCollectionChange>(history[0]).Added[0].Value);
        Assert.Same(second, Assert.IsType<ModelCollectionChange>(history[1]).Added[0].Value);
        Assert.True(history[1].Undo());
        Assert.True(history[0].Undo());
        Assert.Empty(owner.Stations);
    }

    [Fact]
    public void OpaqueValuesAreProjectedOnlyForReadOnlyBindingEvents()
    {
        var items = new ScalarList<object?>(-1, false, true, default, false, untypedObjectElements: true);
        var mutable = Watch(items);
        var projected = Watch(items.AsReadOnly());
        var child = new Station();
        items.Add(child);
        Assert.Same(child, Assert.Single(mutable.Events).NewItems![0]);
        Assert.Same(child.AsReadOnly(), Assert.Single(projected.Events).NewItems![0]);
    }

    [Fact]
    public void EqualChildrenAreReplacedByIdentityAndProjectionUsesViews()
    {
        var group = new Stock.MixedGroup();
        var first = new Stock.Station { Name = "same" };
        var second = new Stock.Station { Name = "same" };
        Assert.Equal(first, second);
        group.Members.Add(first);
        var mutable = Watch(group.Members);
        var projected = Watch(group.AsReadOnly().Members);
        group.Members[0] = second;
        Check(mutable, first, second);
        Check(projected, first.AsReadOnly(), second.AsReadOnly());

        static void Check(Observer output, object first, object second)
        {
            Assert.Equal(["Item[]", "Replace"], output.Trace);
            var edit = Assert.Single(output.Events);
            Assert.Equal(0, edit.OldStartingIndex);
            Assert.Equal(0, edit.NewStartingIndex);
            Assert.Same(first, edit.OldItems![0]);
            Assert.Same(second, edit.NewItems![0]);
        }
    }

    [Fact]
    public void ScalarListsUseOneResetPerBulkEditAndIgnoreEqualSlots()
    {
        var profile = new CollectionProfile();
        var list = profile.Messages;
        var mutable = Watch(list);
        var projected = Watch(profile.AsReadOnly().Messages);
        list.AddRange(["a", null, "b"]);
        list[0] = "a";
        list.ReplaceAll(static value => value);
        list[1] = "c";
        list.Move(0, 2);
        list.Sort(string.CompareOrdinal);
        list.RemoveWhere(static value => value != "c");
        list.Clear();
        list.Clear();
        Assert.Equal(["Count", "Item[]", "Reset", "Item[]", "Replace", "Item[]", "Move", "Item[]", "Reset",
            "Count", "Item[]", "Reset", "Count", "Item[]", "Remove"], mutable.Trace);
        Assert.Equal(mutable.Trace, projected.Trace);
        Assert.Null(projected.Events[1].OldItems![0]);
        Assert.Equal("c", projected.Events[1].NewItems![0]);
        AssertMove(projected.Events[2], 0, 2, "a");
        Assert.Null(projected.Events[3].NewItems);
        Assert.Null(projected.Events[3].OldItems);

        var unique = Watch(profile.Phases);
        profile.Phases.Add("A");
        Assert.False(profile.Phases.Add("A"));
        Assert.Throws<ArgumentException>(() => profile.Phases.Insert(0, "A"));
        Assert.Single(unique.Events);
        Assert.IsNotAssignableFrom<INotifyCollectionChanged>(profile.Levels);
        Assert.IsNotAssignableFrom<INotifyCollectionChanged>(profile.Limits);
    }

    [Fact]
    public void KeyedAndUnkeyedMovesRememberDirectionThroughUndoAndRedo()
    {
        var inventory = new KeyedInventory();
        var left = new KeyedItem { Sku = "a" };
        inventory.Products.AddRange([left, new KeyedItem { Sku = "b" }]);
        var view = Watch(inventory.AsReadOnly().Products);
        Assert.Throws<ArgumentException>(() => inventory.Products.Add(new KeyedItem { Sku = "a" }));
        Check(inventory.VmfChanges, () => inventory.Products.Move(0, 1), view, left.AsReadOnly());

        var workshop = new Workshop();
        var first = new Station();
        workshop.Stations.AddRange([first, new Station()]);
        var mutable = Watch(workshop.Stations);
        Check(workshop.VmfChanges, () => workshop.Stations.Move(0, 1), mutable, first);

        var profile = new CollectionProfile();
        profile.Messages.AddRange(["a", "b"]);
        Check(profile.VmfChanges, () => profile.Messages.Move(0, 1), Watch(profile.Messages), "a");

        static void Check(ModelChanges changes, Action move, Observer result, object item)
        {
            changes.Start();
            move();
            changes.Stop();
            var edit = Assert.Single(changes.History);
            Assert.True(edit.Undo());
            Assert.True(edit.Redo());
            Assert.Equal(["Item[]", "Move", "Item[]", "Move", "Item[]", "Move"], result.Trace);
            AssertMove(result.Events[0], 0, 1, item);
            AssertMove(result.Events[1], 1, 0, item);
            AssertMove(result.Events[2], 0, 1, item);
        }
    }

    [Fact]
    public void OppositeSideWritesAndSparseBuilderEditsAreObservable()
    {
        var owner = new Endpoint();
        var first = new Endpoint();
        var second = new Endpoint();
        var link = Watch(owner.Links);
        var linkView = Watch(owner.AsReadOnly().Links);
        first.Panels.Add(owner);
        owner.Links.Add(second);
        owner.Links.Move(1, 0);
        AssertMove(link.Events[2], 1, 0, second);
        AssertMove(linkView.Events[2], 1, 0, second.AsReadOnly());
        first.Panels.Remove(owner);
        Assert.Same(first.AsReadOnly(), linkView.Events[3].OldItems![0]);
        Assert.Equal(1, linkView.Events[3].OldStartingIndex);
        owner.Links.ReplaceBuilderContents([first, second, new Endpoint()]);
        Assert.Equal(Reset, linkView.Events[4].Action);
        Assert.Equal(link.Trace, linkView.Trace);

        var list = Watch(owner.Groups);
        var listView = Watch(owner.AsReadOnly().Groups);
        first.Members.Add(owner);
        Assert.Same(first.AsReadOnly(), Assert.Single(listView.Events).NewItems![0]);
        owner.Groups.AddRange([null, first]);
        first.Members.Remove(owner);
        Assert.Equal([Add, Reset, Reset], list.Events.Select(e => e.Action));
        Assert.Equal(list.Trace, listView.Trace);
        Assert.Null(Assert.Single(owner.Groups));
    }

    [Fact]
    public void RemovingADuplicateDropsOneHandlerAndLastRemovalDisconnects()
    {
        var owner = new Workshop();
        var list = owner.AsReadOnly().Stations;
        var collection = Assert.IsAssignableFrom<INotifyCollectionChanged>(list);
        var properties = Assert.IsAssignableFrom<INotifyPropertyChanged>(list);
        int calls = 0;
        int names = 0;
        NotifyCollectionChangedEventHandler handler = (_, _) => calls++;
        PropertyChangedEventHandler property = (_, _) => names++;
        collection.CollectionChanged += handler;
        collection.CollectionChanged += handler;
        properties.PropertyChanged += property;
        owner.Stations.Add(new Station());
        collection.CollectionChanged -= handler;
        owner.Stations.Clear();
        collection.CollectionChanged -= handler;
        owner.Stations.Add(new Station());
        properties.PropertyChanged -= property;
        owner.Stations.Clear();
        Assert.Equal(3, calls);
        Assert.Equal(6, names);
    }

    [Fact]
    public void BindingReentryKeepsModelCallbacksAndJournalInCausalOrder()
    {
        var profile = new CollectionProfile();
        var trace = new List<string>();
        profile.Messages.CollectionChanged += (_, e) =>
        {
            if (e.Action != Add) return;
            trace.Add("binding:" + e.NewItems![0]);
            if (profile.Messages.Count == 1) profile.Messages.Add("nested");
        };
        using var direct = profile.Messages.AddListener(e => trace.Add("direct:" + e.Added.FirstOrDefault().Value));
        using var model = profile.VmfChanges.AddPropertyListener("messages", e =>
            trace.Add("model:" + ((ModelCollectionChange)e).Added.FirstOrDefault()?.Value));
        var binding = new JournalBinding("bindings", 1, _ => "profile");
        using var recorder = JournalRecorder<CollectionProfile>.Start(profile, Values.ModelSnapshot.Registry, binding, "0", 0);
        profile.Messages.Add("outer");
        var journal = recorder.Finish();
        Assert.Equal(["direct:outer", "model:outer", "binding:outer", "direct:nested", "model:nested", "binding:nested"], trace);
        var replay = JournalReplayer.Replay(new CollectionProfile(), binding, "0", journal, Values.ModelSnapshot.Registry);
        Assert.Equal(["outer", "nested"], replay.Messages.AsEnumerable());
    }

    [Fact]
    public void FailedObserversDoNotSkipDeliveryOrLoseUndo()
    {
        var owner = new Workshop();
        var first = new InvalidOperationException("count");
        var second = new InvalidOperationException("list");
        owner.Stations.PropertyChanged += (_, e) => { if (e.PropertyName == "Count") throw first; };
        owner.Stations.CollectionChanged += (_, _) => throw second;
        var mutable = Watch(owner.Stations);
        var projected = Watch(owner.AsReadOnly().Stations);
        owner.VmfChanges.Start();
        var child = new Station();
        Assert.Same(first, Assert.Throws<InvalidOperationException>(() => owner.Stations.Add(child)));
        owner.VmfChanges.Stop();
        Assert.Same(second, Assert.Single(ModelChanges.GetSuppressedObserverExceptions(first)));
        Assert.Same(owner, child.Workshop);
        Assert.True(Assert.Single(owner.VmfChanges.History).CanUndo);
        Assert.Equal(["Count", "Item[]", "Add"], mutable.Trace);
        Assert.Equal(mutable.Trace, projected.Trace);
    }

    private static void AssertMove(NotifyCollectionChangedEventArgs edit, int from, int to, object item)
    {
        Assert.Equal(Move, edit.Action);
        Assert.Equal(from, edit.OldStartingIndex);
        Assert.Equal(to, edit.NewStartingIndex);
        Assert.Same(item, edit.NewItems![0]);
        Assert.Same(item, edit.OldItems![0]);
    }

    private sealed record Observer(List<string> Trace, List<NotifyCollectionChangedEventArgs> Events);

    private static Observer Watch(object source)
    {
        var output = new Observer([], []);
        Assert.IsAssignableFrom<INotifyCollectionChanged>(source).CollectionChanged += (sender, args) =>
        {
            Assert.Same(source, sender);
            output.Trace.Add(args.Action.ToString());
            output.Events.Add(args);
        };
        Assert.IsAssignableFrom<INotifyPropertyChanged>(source).PropertyChanged += (sender, args) =>
        {
            Assert.Same(source, sender);
            output.Trace.Add(args.PropertyName!);
        };
        return output;
    }
}

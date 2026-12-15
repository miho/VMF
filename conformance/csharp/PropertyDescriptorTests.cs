using Eu.Mihosoft.Vmf.Conformance.Covariance;
using Eu.Mihosoft.Vmf.Conformance.Multiplebases;
using Eu.Mihosoft.Vmf.Conformance.Namedinverse;
using Eu.Mihosoft.Vmf.Conformance.Values;
using Eu.Mihosoft.Vmf.Example.Workshops;
using Mihosoft.Vmf.Runtime;
using Xunit;
using WorkshopModel = Eu.Mihosoft.Vmf.Example.Workshops.ModelSnapshot;

namespace Vmf.CSharp.Conformance;

public class PropertyDescriptorTests
{
    [Fact]
    public void ScalarObservationSharesTheExistingStreamAndUndoHistory()
    {
        var station = new Station { Name = "old" };
        var name = Station.Properties.Name;
        var raw = new List<ModelChange>();
        var typed = new List<ModelValueChange<Station, string?>>();
        using var watch = station.VmfChanges.AddPropertyListener("name", raw.Add);
        station.VmfChanges.Start();
        using (name.Observe(station, typed.Add))
        {
            name.Set(station, "new");
            station.Name = "new";
            station.Name = "last";
        }
        station.VmfChanges.Stop();
        Assert.Equal("last", name.Get(station));
        Assert.Equal(2, typed.Count);
        Assert.Equal(raw.Select(c => (c.Source, c.PropertyName, c.OldValue, c.NewValue)),
            typed.Select(c => ((object)c.Source, c.PropertyName, (object?)c.OldValue, (object?)c.NewValue)));
        Assert.True(Assert.Single(station.VmfChanges.Transactions).Undo());
        Assert.Equal("old", station.Name);
        Assert.Equal(2, typed.Count);
        Assert.True(raw.Count > typed.Count);
    }

    [Fact]
    public void ManagedMembershipMaintainsOppositesAndProjectsReadOnlyDeltas()
    {
        var site = new WorkshopSite();
        var workshop = new Workshop();
        var station = new Station();
        site.Workshops.Add(workshop);
        var stations = Workshop.Properties.Stations;
        var projected = Workshop.ReadOnlyProperties.Stations;
        var view = workshop.AsReadOnly();
        var deltas = new List<ModelDelta<IReadOnlyWorkshop, IReadOnlyStation, object>>();
        var changes = new List<ModelValueChange<IReadOnlyStation, IReadOnlyWorkshop?>>();
        using var observe = projected.ObserveRecursive(site.AsReadOnly(), deltas.Add);
        using var inverse = Station.ReadOnlyProperties.Workshop.Observe(station.AsReadOnly(), changes.Add);
        Assert.Same(workshop.Stations, stations.Get(workshop));
        Assert.Equal("workshop", stations.Metadata.OppositeName);
        Assert.True(stations.Property(workshop).IsContainment);
        Assert.False(projected.Property(view).CanWrite);
        stations.Get(workshop).Add(station);
        Assert.Same(workshop, station.Workshop);
        Assert.Same(station.AsReadOnly(), Assert.Single(projected.Get(view)));
        Assert.Same(view, Assert.Single(changes).NewValue);
        Station.Properties.Workshop.Set(station, null);
        Assert.Empty(workshop.Stations);
        Assert.Equal(2, deltas.Count);
        Assert.Same(view, deltas[0].Source);
        var entry = Assert.Single(deltas[0].Added);
        Assert.Equal(0, entry.Index);
        Assert.Same(station.AsReadOnly(), entry.Value);
        Assert.Equal(entry, Assert.Single(deltas[1].Removed));
        Assert.Same(view, changes[1].OldValue);
        Assert.Null(changes[1].NewValue);
    }

    [Fact]
    public void RecursiveObservationDisambiguatesNamesAndMatchesBothKindsOfSource()
    {
        var grammar = new Grammar();
        var rule = new Rule();
        var member = new Member();
        grammar.Rules.Add(rule);
        Rule.VmfProperties.Properties.Get(rule).Add(member);
        var name = Rule.VmfProperties.Name;
        var viewed = Rule.ReadOnlyProperties.Name;
        var names = new List<string?>();
        var events = new List<ReadOnlyModelChange>();
        var batches = new List<ModelEditBatch>();
        using var watch = name.ObserveRecursive(grammar, change => names.Add(change.NewValue));
        using var view = rule.AsReadOnly().VmfChanges.AddLocalListener(events.Add);
        using var after = grammar.VmfChanges.AfterEdit(batches.Add);
        grammar.Edit(() =>
        {
            rule.Name = "rule";
            member.Name = "member";
        });
        Assert.Equal("rule", Assert.Single(names));
        var batch = Assert.Single(batches);
        Assert.Equal(2, batch.Changes.Count);
        Assert.Same(rule, Assert.Single(batch.Changes, name.Matches).Source);
        Assert.Same(rule, Assert.Single(batch.Changes, viewed.Matches).Source);
        Assert.True(name.Matches(Assert.Single(events)));
        Assert.True(viewed.Matches(Assert.Single(events)));
        Assert.False(Member.Properties.Name.Matches(Assert.Single(events)));
        grammar.Rules.Clear();
        rule.Name = "detached";
        Assert.Single(names);
    }

    [Fact]
    public void GenericMetadataIsSharedButApplicationsRemainDistinctEvenThroughViews()
    {
        var catalog = new Catalog();
        var item = new Instrument();
        var products = Catalog.Properties.Products;
        Assert.Same(WorkshopModel.TypeCatalog.Find(typeof(Catalog))!.FindProperty("products"), products.Metadata);
        Assert.Same(products.Metadata, Catalog.ReadOnlyProperties.Products.Metadata);
        Assert.Equal("eu.mihosoft.vmf.example.workshops.Shelf.products", products.DeclarationId);
        Assert.Equal(Shelf<Instrument>.Properties.Products.DeclarationId, products.DeclarationId);
        Assert.Equal("items", products.WireName);
        Assert.Equal(ModelValueKind.Model, products.Metadata.ValueType.Kind);
        Assert.Equal(ModelValueKind.Parameter, Shelf<Instrument>.Properties.Products.Metadata.ValueType.Kind);
        products.Get(catalog).Add(item);
        var other = Shelf<Thermometer>.ReadOnlyProperties.Featured;
        var view = catalog.AsReadOnly();
        var changes = new List<ModelChange>();
        int calls = 0;
        using var watch = catalog.VmfChanges.AddPropertyListener("featured", changes.Add);
        using var mismatched = other.ObserveRecursive(view, _ => calls++);
        Shelf<Instrument>.Properties.Featured.Set(catalog, item);
        var change = Assert.Single(changes);
        Assert.True(Shelf<Instrument>.ReadOnlyProperties.Featured.Matches(change));
        Assert.False(other.Matches(change));
        Assert.Equal(0, calls);
        Assert.Throws<ArgumentException>(() => other.Get(view));
        Assert.Same(item.AsReadOnly(), Shelf<Instrument>.ReadOnlyProperties.Featured.Get(view));
    }

    [Fact]
    public void NarrowAndSecondaryOwnersUseTheEffectiveMember()
    {
        var pick = new NarrowPick();
        var item = new ClassifiedItem();
        var broad = PickTrait.Properties.Current;
        var viewed = PickTrait.ReadOnlyProperties.Current;
        var events = new List<ModelValueChange<PickTrait, PickableItem?>>();
        using var watch = broad.Observe(pick, events.Add);
        NarrowPick.Properties.Current.Set(pick, item);
        Assert.Same(item, Assert.Single(events).NewValue);
        Assert.Same(item, broad.Get(pick));
        Assert.Same(item.AsReadOnly(), viewed.Get(pick.AsReadOnly()));
        Assert.Equal(typeof(ClassifiedItem), broad.Property(pick).ValueType);
        Assert.False(viewed.Property(pick).CanWrite);
        Assert.Null(broad.GetType().GetMethod("Set"));
        var exact = new ExactPick();
        ExactPick.Properties.Current.Set(exact, item);
        Assert.Same(item, broad.Get(exact));
        var joined = new JoinedRecord();
        SecondaryRecord.Properties.Weight.Set(joined, 33);
        Assert.Equal(33, JoinedRecord.Properties.Weight.Get(joined));
        var tag = new ValueTag("green");
        Assert.Equal("green", ValueTag.Properties.Title.Get(tag));
        Assert.Null(ValueTag.Properties.Title.GetType().GetMethod("Observe"));
    }

    [Fact]
    public void RejectedKeyWritesAndDuplicateInsertionsDoNotProduceCallbacks()
    {
        var inventory = new KeyedInventory();
        var item = new KeyedItem { Sku = "one" };
        inventory.Products.Add(item);
        inventory.Products.Add(new KeyedItem { Sku = "two" });
        var sku = KeyedItem.Properties.Sku;
        int changes = 0;
        using var watch = sku.Observe(item, _ => changes++);
        Assert.ThrowsAny<ArgumentException>(() => sku.Set(item, "two"));
        Assert.Equal("one", sku.Get(item));
        Assert.Equal(0, changes);
        sku.Set(item, "three");
        Assert.Equal(1, changes);

        var profile = new CollectionProfile();
        var phases = CollectionProfile.Properties.Phases;
        Assert.Equal(3, phases.Metadata.UpperBound);
        var raw = new List<ModelChange>();
        var typed = new List<ModelDelta<CollectionProfile, string, object>>();
        using var edits = phases.Observe(profile, typed.Add);
        using var dynamicEdits = profile.VmfChanges.AddPropertyListener("phases", raw.Add);
        phases.Get(profile).AddRange(["first", "second"]);
        Assert.False(profile.Phases.Add("first"));
        Assert.ThrowsAny<ArgumentException>(() => profile.Phases.AddRange(["third", "fourth"]));
        var additions = Assert.IsType<ModelCollectionChange>(Assert.Single(raw)).Added;
        Assert.Equal(additions.Select(e => (e.Index, (string)e.Value!)),
            Assert.Single(typed).Added.Select(e => (e.Index, e.Value)));
    }

    [Fact]
    public void MapDeltasPreserveKeysAndNullValues()
    {
        var profile = new CollectionProfile();
        var limits = CollectionProfile.Properties.Limits;
        var events = new List<ModelDelta<CollectionProfile, long?, string>>();
        using var watch = limits.Observe(profile, events.Add);
        limits.Get(profile)["speed"] = 42L;
        profile.Limits["speed"] = null;
        Assert.Equal(2, events.Count);
        var before = Assert.Single(events[1].Removed);
        var after = Assert.Single(events[1].Added);
        Assert.Equal("speed", before.Key);
        Assert.Equal(before.Key, after.Key);
        Assert.Equal(42L, before.Value);
        Assert.Null(after.Value);
    }
}

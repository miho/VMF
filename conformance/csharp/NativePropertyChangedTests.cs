using System.ComponentModel;
using Eu.Mihosoft.Vmf.Conformance.Hierarchy;
using Eu.Mihosoft.Vmf.Conformance.Opposites;
using Eu.Mihosoft.Vmf.Conformance.Values;
using Xunit;

namespace Vmf.CSharp.Conformance;

public sealed class NativePropertyChangedTests
{

    [Fact]
    public void InheritedRoleMembersReportTheClrNameInsteadOfTheWireAlias()
    {
        var model = new CatalogItem();
        NamedItem primary = model;
        IRatedItem secondary = model;
        var view = model.AsReadOnly();
        var actual = new List<string?>();
        var readOnly = new List<string?>();
        ((INotifyPropertyChanged)primary).PropertyChanged += (_, args) => actual.Add(args.PropertyName);
        ((INotifyPropertyChanged)view).PropertyChanged += (_, args) => readOnly.Add(args.PropertyName);
        primary.Name = "label on wire";
        secondary.Rating = 7;
        model.Code = "derived";

        Assert.Equal([nameof(CatalogItem.Name), nameof(CatalogItem.Rating), nameof(CatalogItem.Code)], actual);
        Assert.Equal(actual, readOnly);
    }

    [Fact]
    public void ExplicitEventKeepsAModeledPropertyChangedMemberUsable()
    {
        var model = new EventNamedFields();
        var reported = new List<string?>();
        ((INotifyPropertyChanged)model).PropertyChanged += (_, args) => reported.Add(args.PropertyName);
        model.PropertyChanged = "modeled value";
        model.Event = "ordinary model keyword";

        Assert.Equal("modeled value", model.AsReadOnly().PropertyChanged);
        Assert.Equal([nameof(EventNamedFields.PropertyChanged), nameof(EventNamedFields.Event)], reported);
    }

    [Fact]
    public void CombinedDuplicateHandlersUseClrRemovalAndReleaseTheirRawRelay()
    {
        var model = new ArchiveNode();
        var notifier = (INotifyPropertyChanged)model;
        var trace = new List<string>();
        PropertyChangedEventHandler first = (_, _) => trace.Add("first");
        PropertyChangedEventHandler second = (_, _) => trace.Add("second");
        PropertyChangedEventHandler pair = first + second;
        using var before = model.VmfChanges.AddDirectPropertyListener(_ => trace.Add("raw before"));
        notifier.PropertyChanged += pair;
        notifier.PropertyChanged += first;
        using var after = model.VmfChanges.AddDirectPropertyListener(_ => trace.Add("raw after"));

        model.Name = "one";
        Assert.Equal(["raw before", "first", "second", "first", "raw after"], trace);
        trace.Clear();
        notifier.PropertyChanged -= first;
        model.Name = "two";
        Assert.Equal(["raw before", "first", "second", "raw after"], trace);
        trace.Clear();
        notifier.PropertyChanged -= pair;
        model.Name = "three";
        Assert.Equal(["raw before", "raw after"], trace);
        trace.Clear();
        notifier.PropertyChanged += second;
        model.Name = "four";
        Assert.Equal(["raw before", "raw after", "second"], trace);
        trace.Clear();

        model.Trail.Add(new ArchiveNode());
        model.Children.Add(new ArchiveNode());
        model.Children[0]!.Name = "recursive only";
        Assert.Empty(trace);
    }

    [Fact]
    public void ContainmentOppositesAndNoOpEditsRaiseClrPropertyChangedNames()
    {
        var firstOwner = new ArchiveNode { Name = "first" };
        var secondOwner = new ArchiveNode { Name = "second" };
        var child = new ArchiveNode { Name = "child" };
        var ownerEvents = new List<string?>();
        var childEvents = new List<string?>();
        var readOnlyChildEvents = new List<string?>();
        ((INotifyPropertyChanged)firstOwner).PropertyChanged += (_, args) => ownerEvents.Add(args.PropertyName);
        ((INotifyPropertyChanged)child).PropertyChanged += (_, args) => childEvents.Add(args.PropertyName);
        ((INotifyPropertyChanged)child.AsReadOnly()).PropertyChanged += (_, args) => readOnlyChildEvents.Add(args.PropertyName);

        firstOwner.Name = "first";
        Assert.Empty(ownerEvents);

        firstOwner.Inset = child;
        secondOwner.Inset = child;
        Assert.Equal([nameof(ArchiveNode.Inset), nameof(ArchiveNode.Inset)], ownerEvents);
        Assert.Equal([nameof(ArchiveNode.InsetOf), nameof(ArchiveNode.InsetOf), nameof(ArchiveNode.InsetOf)], childEvents);
        Assert.Equal(childEvents, readOnlyChildEvents);

        var left = new Partner { Name = "left" };
        var right = new Partner { Name = "right" };
        var rightEvents = new List<string?>();
        ((INotifyPropertyChanged)right).PropertyChanged += (_, args) => rightEvents.Add(args.PropertyName);
        left.PartnerReference = right;
        left.PartnerReference = null;
        Assert.Equal([nameof(Partner.PartnerReference), nameof(Partner.PartnerReference)], rightEvents);
    }
}

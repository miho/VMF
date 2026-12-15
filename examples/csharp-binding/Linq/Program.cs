using System.Collections.Specialized;
using Eu.Mihosoft.Vmf.Example.Workshops;
using NMF.Expressions.Linq;
using static System.Collections.Specialized.NotifyCollectionChangedAction;

var workshop = new Workshop();
var first = new Station { Name = "off" };
var second = new Station { Name = "on" };
workshop.Stations.Add(first);

var active = workshop.Stations.WithUpdates().Where(s => s.Name == "on");
var activeView = workshop.AsReadOnly().Stations.WithUpdates().Where(s => s.Name == "on");
var mutable = Watch(active);
var projected = Watch(activeView);
first.Name = "on";
workshop.Stations.Add(second);
first.Name = "off";
if (!ReferenceEquals(active.Single(), second) || !ReferenceEquals(activeView.Single(), second.AsReadOnly()))
    throw new InvalidOperationException("Expected only the newly added station to be active.");
second.Workshop = new Workshop();
if (!mutable.SequenceEqual([Add, Add, Remove, Remove]) || !projected.SequenceEqual(mutable))
    throw new InvalidOperationException($"Unexpected query events: {string.Join(", ", mutable)} / {string.Join(", ", projected)}");
Console.WriteLine($"Both filtered queries: {string.Join(", ", mutable)}");

mutable.Clear();
projected.Clear();
workshop.VmfChanges.Edit(() =>
{
    first.Name = "on";
    first.Name = "off";
});
if (active.Any() || activeView.Any() || !mutable.SequenceEqual([Add, Remove]) || !projected.SequenceEqual(mutable))
    throw new InvalidOperationException("Expected both intermediate membership changes inside the edit.");
Console.WriteLine($"Both NMF queries inside one edit: {string.Join(", ", mutable)}");

static List<NotifyCollectionChangedAction> Watch(INotifyCollectionChanged query)
{
    var changes = new List<NotifyCollectionChangedAction>();
    query.CollectionChanged += (_, e) => changes.Add(e.Action);
    return changes;
}

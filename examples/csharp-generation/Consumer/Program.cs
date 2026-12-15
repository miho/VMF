using Eu.Mihosoft.Vmf.Example.Workshops;
using System.Collections.Specialized;

var site = ModelSnapshot.Read<WorkshopSite>(File.ReadAllText(args[0]));
var left = site.Workshops[0];
var right = site.Workshops[1];
var shared = left.Favorites.Single();
if (!ReferenceEquals(shared, right.Stations[0]) || !ReferenceEquals(shared.Workshop, right))
    throw new InvalidDataException("The favorite must refer to the station in the other workshop.");

var use = ModelSnapshot.Reflection.FindUsages(site.AsReadOnly(), shared).Single();
if (!Workshop.Properties.Favorites.Matches(use) || !ReferenceEquals(use.Owner, left.AsReadOnly()))
    throw new InvalidDataException("The read-only usage must identify the first workshop's favorite.");

var actions = new List<NotifyCollectionChangedAction>();
((INotifyCollectionChanged)left.AsReadOnly().Stations).CollectionChanged += (_, e) => actions.Add(e.Action);
shared.Workshop = left;
right.Stations.Insert(0, shared);
if (!actions.SequenceEqual([NotifyCollectionChangedAction.Add, NotifyCollectionChangedAction.Remove]))
    throw new InvalidOperationException("The read-only station list missed a move between workshops.");
File.WriteAllText(args[1], ModelSnapshot.Write(site));
Console.WriteLine("Workshop favorite and native collection binding verified.");

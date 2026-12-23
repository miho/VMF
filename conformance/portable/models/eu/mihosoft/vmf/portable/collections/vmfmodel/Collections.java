package eu.mihosoft.vmf.portable.collections.vmfmodel;

import eu.mihosoft.vcollections.VMap;
import eu.mihosoft.vmf.core.Container;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.DefaultValue;
import eu.mihosoft.vmf.core.Immutable;
import eu.mihosoft.vmf.core.Keyed;
import eu.mihosoft.vmf.core.Multiplicity;
import eu.mihosoft.vmf.core.Refers;

import java.util.List;
import java.util.Set;

// The collections module: sets, ordered sets, bounded lists, maps and keyed containment.
// From test-suite vmftest/multiplicity, managedmap, keyed, collectioncontract and referenceends (2025, 2026).
interface Catalog {
    Set<String> getTags();

    @Multiplicity(upper = 2)
    Set<Integer> getCodes();

    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET, upper = 3)
    List<String> getStages();

    @Multiplicity(upper = 2)
    List<Integer> getSamples();

    // An ordinary list: no bound, null elements allowed.
    String[] getNotes();

    VMap<String, Integer> getPorts();

    @Multiplicity(upper = 2)
    VMap<Integer, String> getLabels();

    @Contains(opposite = "catalog")
    @Keyed(by = "sku")
    Item[] getItems();

    @Contains
    @Keyed(by = "target")
    Binding[] getBindings();

    // Bounds of model collections are checked by validation only.
    @Contains
    @Multiplicity(upper = 1)
    Item[] getSpares();

    Settings getSettings();
}

interface Bin {
    @Contains(opposite = "bin")
    Set<Part> getItems();
}

interface Part {
    @Container(opposite = "items")
    Bin getBin();
}

interface Item {
    String getSku();

    String getName();

    @Container(opposite = "items")
    Catalog getCatalog();
}

// Keyed by a model reference: keys compare by identity.
interface Binding {
    Item getTarget();

    String getNote();
}

@Immutable
interface Settings {
    Set<String> getFlags();

    VMap<String, Boolean> getSwitches();

    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET)
    List<String> getSteps();
}

// Ordered and unordered reference sets, with and without an opposite.
interface Picks {
    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET)
    Item[] getChoices();

    Set<Item> getFavorites();
}

interface Team {
    @Refers(opposite = "teams")
    Set<Member> getMembers();
}

interface Member {
    String getName();

    @Refers(opposite = "members")
    Team[] getTeams();
}

// Collection defaults (K12): literal lists, ordered sets, sets and maps.
interface Presets {
    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET)
    @DefaultValue("java.util.List.of(\"draft\", \"review\")")
    List<String> getStages();

    @DefaultValue("java.util.Set.of(\"new\")")
    Set<String> getTags();

    @Multiplicity(upper = 3)
    @DefaultValue("java.util.List.of(1L, 2L)")
    List<Long> getLimits();

    @DefaultValue("java.util.Map.of(\"http\", 80)")
    VMap<String, Integer> getPorts();
}

// A reference set whose default is a new object for each owner (K12).
interface Starter {
    @DefaultValue("java.util.List.of(Item.newBuilder().withSku(\"starter\").build())")
    Set<Item> getPicks();
}

@Immutable
interface FrozenPresets {
    @DefaultValue("java.util.Set.of(\"new\")")
    Set<String> getTags();
}

// A single owner for atomic edits involving all membership and opposite shapes.
interface Roster {
    VMap<String, Integer> getPorts();
    Set<String> getTags();

    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET, upper = 3)
    List<String> getStages();

    @Contains Bin[] getBins();
    @Contains Team[] getTeams();
    @Contains Member[] getMembers();

    Set<Member> getSelected();
    @Multiplicity(kind = Multiplicity.Kind.ORDERED_SET)
    Member[] getQueue();
}

// Keyed containment with both inverse ownership and one-way identity keys.
interface Inventory {
    @Contains Stock[] getStores();
    @Contains @Keyed(by = "code") Rate[] getRates();
}

interface Stock {
    @Contains(opposite = "stock") @Keyed(by = "sku") Product[] getItems();
    @Contains @Keyed(by = "target") Set<Binding> getBindings();
}

interface Product {
    @Container(opposite = "items") Stock getStock();
    String getSku();
}

interface Rate {
    double getCode();
}

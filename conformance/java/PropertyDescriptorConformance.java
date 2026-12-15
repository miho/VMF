package eu.mihosoft.vmf.conformance;

import eu.mihosoft.vmf.conformance.covariance.ClassifiedItem;
import eu.mihosoft.vmf.conformance.covariance.ColorTag;
import eu.mihosoft.vmf.conformance.covariance.ExactPick;
import eu.mihosoft.vmf.conformance.covariance.NarrowPick;
import eu.mihosoft.vmf.conformance.covariance.PickTrait;
import eu.mihosoft.vmf.conformance.covariance.PickableItem;
import eu.mihosoft.vmf.conformance.covariance.ReadOnlyClassifiedItem;
import eu.mihosoft.vmf.conformance.covariance.ReadOnlyNarrowPick;
import eu.mihosoft.vmf.conformance.covariance.ReferenceShowcase;
import eu.mihosoft.vmf.conformance.genericscalars.Counts;
import eu.mihosoft.vmf.conformance.genericscalars.Labels;
import eu.mihosoft.vmf.conformance.genericscalars.Series;
import eu.mihosoft.vmf.conformance.genericscalars.Telemetry;
import eu.mihosoft.vmf.conformance.namedinverse.Grammar;
import eu.mihosoft.vmf.conformance.namedinverse.Member;
import eu.mihosoft.vmf.conformance.namedinverse.ReadOnlyMember;
import eu.mihosoft.vmf.conformance.namedinverse.ReadOnlyRule;
import eu.mihosoft.vmf.conformance.namedinverse.Rule;
import eu.mihosoft.vmf.conformance.values.CollectionProfile;
import eu.mihosoft.vmf.conformance.values.ScalarEntry;
import eu.mihosoft.vmf.example.workshops.Catalog;
import eu.mihosoft.vmf.example.workshops.Instrument;
import eu.mihosoft.vmf.example.workshops.ReadOnlyInstrument;
import eu.mihosoft.vmf.example.workshops.ReadOnlyShelf;
import eu.mihosoft.vmf.example.workshops.Shelf;
import eu.mihosoft.vmf.runtime.core.Change;
import eu.mihosoft.vmf.runtime.core.ModelProperty;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

final class PropertyDescriptorConformance {
    private PropertyDescriptorConformance() { }

    public static void main(String[] args) {
        sameNameAndOpposites();
        narrowedReferences();
        genericApplications();
        collectionDeltas();
        System.out.println("Java verified typed property access, observation, projections and generic declarations.");
    }

    private static void sameNameAndOpposites() {
        var root = Grammar.newInstance();
        var rule = Rule.newInstance();
        var member = Member.newInstance();
        root.getRules().add(rule);
        var name = Member.Properties.name;
        try {
            name.observeRecursive(root.asReadOnly(), event -> { });
            throw new AssertionError("accepted mutable descriptor on a read-only tree");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("ReadOnlyMember"), "actionable projection error");
        }
        var typed = new ArrayList<String>();
        var dynamic = new ArrayList<String>();
        var selected = new ArrayList<Change>();
        var changes = root.vmf().changes();
        var local = name.observe(member, event -> {
            check(event.source() == member && event.propertyName().equals("name"), "typed source");
            typed.add(event.oldValue() + ">" + event.newValue());
        });
        var ordinary = member.vmf().changes().addPropertyListener("name", change -> {
            var value = change.propertyChange().orElseThrow();
            dynamic.add(value.oldValue() + ">" + value.newValue());
        });
        var recursive = new ArrayList<String>();
        var descendant = name.observeRecursive(root, event -> recursive.add(event.newValue()));
        var completion = changes.afterEdit(batch -> batch.changes().stream().filter(name::matches).forEach(selected::add));
        var projected = new ArrayList<ReadOnlyMember>();
        var projectedLists = ReadOnlyRule.Properties.properties.observeRecursive(root.asReadOnly(), event -> {
            check(event.source() == rule.asReadOnly() && event.addedIndices().equals(List.of(0)), "projected owner");
            projected.addAll(event.added());
        });
        changes.start();
        root.vmf().edit(() -> {
            Rule.Properties.properties.get(rule).add(member);
            check(Member.Properties.parent.get(member) == rule, "opposite installed");
            rule.setName("Unrelated");
            name.set(member, "First");
            member.setName("Second");
            name.set(member, "Second");
        });
        changes.stop();
        check(typed.equals(dynamic) && typed.size() == 2, "same live trace including no-op suppression");
        check(recursive.equals(List.of("First", "Second")), "recursive selection excludes rule.name");
        check(selected.size() == 2 && selected.get(0).object() == member, "edit batch selection");
        check(changes.all().stream().filter(name::matches).count() == 2, "recording sees typed edits");
        check(projected.size() == 1 && projected.get(0) == member.asReadOnly(), "projected list payload");
        local.unsubscribe();
        ordinary.unsubscribe();
        descendant.unsubscribe();
        completion.unsubscribe();
        projectedLists.unsubscribe();
        name.set(member, "Closed");
        check(recursive.size() == 2 && typed.size() == 2, "disposed typed subscriptions");
    }

    private static void narrowedReferences() {
        var root = ReferenceShowcase.newInstance();
        var exact = ExactPick.newInstance();
        var narrow = NarrowPick.newInstance();
        root.setExact(exact);
        root.setNarrow(narrow);
        var item = ClassifiedItem.newInstance();
        var inherited = PickTrait.Properties.current;
        check(inherited.declarationId().equals(ExactPick.Properties.current.declarationId()), "inherited origin");
        var current = NarrowPick.Properties.current;
        check(!inherited.declarationId().equals(current.declarationId()), "redeclared origin");
        check(current.property(narrow).annotationByKey("vmf:jackson:rename").orElseThrow().getValue()
                .equals("preferred"), "wire name survives narrowing");
        var choices = new ArrayList<PickableItem>();
        var parent = inherited.observeRecursive(root, event -> choices.add(event.newValue()));
        var views = new ArrayList<ReadOnlyClassifiedItem>();
        var child = ReadOnlyNarrowPick.Properties.current.observeRecursive(root.asReadOnly(), event -> {
            check(event.source() == narrow.asReadOnly(), "projected source");
            views.add(event.newValue());
        });
        var local = ReadOnlyNarrowPick.Properties.current.observe(narrow.asReadOnly(),
                event -> check(event.newValue() == item.asReadOnly(), "projected local event"));
        ExactPick.Properties.current.set(exact, item);
        current.set(narrow, item);
        ClassifiedItem classified = current.get(narrow);
        check(classified == item && inherited.get(narrow) == item, "narrowed getter");
        check(choices.size() == 2 && choices.get(0) == item && choices.get(1) == item, "inherited scope");
        check(views.size() == 1 && views.get(0) == item.asReadOnly(), "narrowed projected scope");
        parent.unsubscribe();
        child.unsubscribe();
        local.unsubscribe();
        var tag = ColorTag.newBuilder().withTitle("Blue").build();
        check("Blue".equals(ColorTag.Properties.title.get(tag)), "immutable inherited getter");
    }

    private static void genericApplications() {
        var telemetry = Telemetry.newInstance();
        var counts = Counts.newInstance();
        var labels = Labels.newInstance();
        telemetry.setCounts(counts);
        telemetry.setLabels(labels);
        var strings = Series.Properties.latest(String.class);
        var integers = Series.Properties.latest(int.class);
        check(integers.typeArguments().equals(List.of(Integer.class)), "boxed primitive argument");
        var texts = new ArrayList<String>();
        var numbers = new ArrayList<Integer>();
        var text = strings.observeRecursive(telemetry, event -> texts.add(event.newValue()));
        var number = integers.observeRecursive(telemetry, event -> numbers.add(event.newValue()));
        strings.set(labels, "OK");
        Counts.Properties.latest.set(counts, 4);
        check(texts.equals(List.of("OK")) && numbers.equals(List.of(4)), "generic filters after forwarding T");
        check(strings.declarationId().equals(Labels.Properties.latest.declarationId()), "specialized origin");
        check(Labels.Properties.named.metadata(labels).getDescriptor().getArguments().get(1).getName()
                .equals("java.lang.String"), "effective metadata");
        text.unsubscribe();
        number.unsubscribe();

        var catalog = Catalog.newInstance();
        var instrument = Instrument.newInstance();
        var products = ReadOnlyShelf.Properties.products(ReadOnlyInstrument.class);
        var projected = new ArrayList<ReadOnlyInstrument>();
        var changes = products.observeRecursive(catalog.asReadOnly(), event -> projected.addAll(event.added()));
        Shelf.Properties.products(Instrument.class).get(catalog).add(instrument);
        check(projected.size() == 1 && projected.get(0) == instrument.asReadOnly(), "projected type argument");
        changes.unsubscribe();
    }

    private static void collectionDeltas() {
        var profile = CollectionProfile.newInstance();
        var limits = CollectionProfile.Properties.limits;
        var mapEdits = new ArrayList<ModelProperty.EntryChange<CollectionProfile, String, Long>>();
        var entries = limits.observe(profile, mapEdits::add);
        limits.get(profile).put("key", null);
        limits.get(profile).put("key", 4L);
        check(mapEdits.size() == 2 && mapEdits.get(1).removed().containsKey("key")
                && mapEdits.get(1).removed().get("key") == null
                && mapEdits.get(1).added().equals(Map.of("key", 4L)), "typed replacement of a null entry");
        entries.unsubscribe();

        var levels = new ArrayList<Double>();
        var members = CollectionProfile.Properties.levels.observe(profile, event -> levels.addAll(event.added()));
        profile.getLevels().add(3.0);
        check(levels.equals(List.of(3.0)), "typed set edit");
        members.unsubscribe();
        var edits = new ArrayList<ModelProperty.ElementChange<CollectionProfile, Integer>>();
        var counts = CollectionProfile.Properties.counts;
        var list = counts.observe(profile, edits::add);
        counts.get(profile).addAll(List.of(1, 2, 3));
        int before = edits.size();
        try {
            counts.get(profile).add(4);
            throw new AssertionError("exceeded multiplicity");
        } catch (IllegalArgumentException expected) { }
        check(before == edits.size() && profile.getCounts().equals(List.of(1, 2, 3)), "rejected edit");
        counts.get(profile).set(1, 5);
        var last = edits.get(edits.size() - 1);
        check(last.removed().equals(List.of(2)) && last.added().equals(List.of(5))
                && last.addedIndices().equals(List.of(1)) && last.removedIndices().equals(List.of(1)), "list slots");
        list.unsubscribe();
        check(counts.metadata(profile).getMultiplicity().getUpper() == 3, "reflected bound");
        check(ScalarEntry.Properties.statusLabel.metadata(ScalarEntry.newInstance()).getConstraints().size() >= 2,
                "reflected constraints");
        check(profile.vmf().reflect().properties().stream().map(p -> p.getName()).collect(Collectors.toList())
                .equals(List.of("counts", "levels", "limits", "markers", "messages", "options", "phases", "readings")),
                "unchanged reflection order");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}

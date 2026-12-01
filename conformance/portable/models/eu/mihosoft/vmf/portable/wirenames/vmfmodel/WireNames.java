package eu.mihosoft.vmf.portable.wirenames.vmfmodel;

import eu.mihosoft.vmf.core.Annotation;
import eu.mihosoft.vmf.core.Container;
import eu.mihosoft.vmf.core.Contains;
import eu.mihosoft.vmf.core.Id;
import eu.mihosoft.vmf.core.InterfaceOnly;
import eu.mihosoft.vmf.core.WireName;

// Dedicated @WireName (type + property, default + format-specific + custom format) and legacy compatibility.

@InterfaceOnly
interface NamedEntry {
    @Id
    String getId();

    @WireName("display_label")
    @WireName(value = "display-label", format = WireName.XML)
    String getLabel();
}

@WireName("catalog")
@WireName(value = "CatalogXml", format = WireName.XML)
@WireName(value = "catalog_pb", format = "protobuf")
interface WireCatalog {
    @WireName("catalog_title")
    @WireName(value = "catalog-title", format = WireName.XML)
    String getTitle();

    @WireName(value = "$ref", format = WireName.JSON)
    @WireName(value = "external-ref", format = WireName.XML)
    String getExternalRef();

    @Contains(opposite = "catalog")
    @WireName("entries")
    WireEntry[] getEntries();

    @WireName("featured_entry")
    WireEntry getFeatured();

    @Contains
    LegacyItem[] getLegacyItems();
}

@WireName("entry")
@WireName(value = "EntryXml", format = WireName.XML)
interface WireEntry extends NamedEntry {
    @Container(opposite = "entries")
    WireCatalog getCatalog();
}

@WireName("special_entry")
@WireName(value = "special_json", format = WireName.JSON)
@WireName(value = "SpecialEntryXml", format = WireName.XML)
interface SpecialEntry extends WireEntry {
    @WireName("metric_val")
    @WireName(value = "metric-val", format = WireName.XML)
    @WireName(value = "metric_pb", format = "protobuf")
    int getMetric();
}

@Annotation(key = "vmf:wire:type", value = "legacy_item")
interface LegacyItem {
    @Annotation(key = "vmf:jackson:rename", value = "legacy_title")
    String getTitle();
}

import { Section, Tool } from "./build/generated/eu/mihosoft/vmf/portable/documents/model.g.js";
import { Counters, Labels, LabelsProperties, SeriesProperties }
    from "./build/generated/eu/mihosoft/vmf/portable/generics/model.g.js";
import { ItemProperties, RankedProperties, SpecialItem, SpecialItemProperties, VersionProperties }
    from "./build/generated/eu/mihosoft/vmf/portable/redeclaration/model.g.js";

function check(ok: boolean): void {
    if (!ok) throw new Error("Typed property contract failed");
}

const item = new SpecialItem(), name = RankedProperties.name;
check(name.declarationId.endsWith(".Ranked.name"));
check(SpecialItemProperties.name.declarationId.endsWith(".SpecialItem.name"));
check(SpecialItemProperties.rank.declarationId === ItemProperties.rank.declarationId);
check(name.bind(item) === item.vmfType.property("name"));
const observed: unknown[] = [];
const stop = name.subscribeRecursive(item, change => observed.push(change.newValue));
item.name = "Revised";
stop();
name.set(item, "Later");
check(observed.length === 1 && observed[0] === "Revised");
const section = new Section(), tool = new Tool();
section.items.add(tool);
const off = section.vmfChanges.addListener(change => check(!name.select(change)));
section.name = tool.name = "Unrelated";
off();

const labels = new Labels(), latest = SeriesProperties<string>().latest;
latest.set(labels, "A");
check(LabelsProperties.latest.get(labels) === "A");
if (false) {
    // @ts-expect-error a different closed application
    latest.get(new Counters());
    // @ts-expect-error generic value
    latest.set(labels, 42);
    // @ts-expect-error immutable value
    VersionProperties.major.set;
}

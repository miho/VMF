// Read the actual compiled registrations without constructing a model or installing codecs.
import {join} from "node:path";
import {pathToFileURL} from "node:url";

const [, , generated, ...packages] = process.argv;
const types = {};
for (const name of packages) {
    const file = join(generated, ...name.split("."), "model.g.js");
    const {ModelSnapshot} = await import(pathToFileURL(file).href);
    for (const type of ModelSnapshot.registry.types) {
        types[type.wireName] = {
            type: type.protobuf,
            fields: Object.fromEntries(type.properties.map(p => [p.name, p.protobuf])),
        };
    }
}
process.stdout.write(JSON.stringify(types));

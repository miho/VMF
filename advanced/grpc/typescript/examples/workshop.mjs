// Run via :vmf:verifyGrpcPolyglot. The model comes from the same declarations as the Java server.
import assert from "node:assert/strict";
import grpc from "@grpc/grpc-js";
import { marshaller, methodDefinition } from "@mihosoft/vmf-grpc";
import { Catalog, Item, ModelSnapshot, Part, Section, Tool } from
    "../../../../conformance/portable/typescript/build/js/build/generated/eu/mihosoft/vmf/portable/documents/model.g.js";

const service = "vmf.workshop.Workshop";
const path = name => "/" + service + "/" + name;
const catalog = marshaller(Catalog, ModelSnapshot.registry);
const item = marshaller(Item, ModelSnapshot.registry);
const methods = {
    edit: methodDefinition(path("Edit"), catalog, catalog),
    watch: methodDefinition(path("Watch"), catalog, catalog, { responseStream: true }),
    collect: methodDefinition(path("Collect"), catalog, catalog, { requestStream: true }),
    exchange: methodDefinition(path("Exchange"), catalog, catalog, { requestStream: true, responseStream: true }),
    adjust: methodDefinition(path("Adjust"), item, item),
};
const Workshop = grpc.makeGenericClientConstructor(methods, service);

function request(size) {
    const tool = new Tool();
    tool.size = size;
    const c = new Catalog();
    c.main = new Section();
    c.main.items.add(tool);
    c.favorite = tool;
    c.highlights.add(tool);
    c.highlights.add(tool);
    c.active = false;
    c.count = 0;
    c.optional = 0;
    c.serial = 9007199254740993n;
    c.ratio = -0;
    return c;
}

function verify(c, size) {
    const tool = c.favorite;
    assert(tool instanceof Tool);
    assert.equal(tool.size, size);
    assert.equal(c.main.items.count, 1);
    assert.equal([...c.main.items][0], tool);
    assert.equal(c.highlights.count, 2);
    for (const entry of c.highlights) assert.equal(entry, tool);
    assert.equal(c.active, false);
    assert.equal(c.count, 0);
    assert.equal(c.optional, 0);
    assert.equal(c.serial, 9007199254740993n);
    assert.equal(c.ratio, -0);
}

const options = () => ({ deadline: Date.now() + 15000 });
const single = invoke => new Promise((resolve, reject) =>
    invoke((error, reply) => error ? reject(error) : resolve(reply)));

async function verifyStream(replies, sizes) {
    let count = 0;
    for await (const reply of replies) verify(reply, sizes[count++]);
    assert.equal(count, sizes.length);
}

const client = new Workshop(process.argv[2], grpc.credentials.createInsecure());
try {
    verify(await single(done => client.edit(request(17), options(), done)), 18);
    await verifyStream(client.watch(request(17), options()), [18, 19]);
    const total = await single(done => {
        const input = client.collect(options(), done);
        input.write(request(17));
        input.end(request(23));
    });
    verify(total, 40);
    const duplex = client.exchange(options());
    duplex.write(request(17));
    duplex.end(request(23));
    await verifyStream(duplex, [18, 24]);

    const adjusted = await single(done => client.adjust(request(17).favorite, options(), done));
    assert(adjusted instanceof Tool);
    assert.equal(adjusted.size, 18);
    await assert.rejects(single(done => client.adjust(new Part(), options(), done)),
        { code: grpc.status.INVALID_ARGUMENT });
    console.log("Node verified all four RPC shapes, the Item variant and invalid input.");
} finally {
    client.close();
}

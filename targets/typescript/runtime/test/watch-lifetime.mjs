import assert from "node:assert/strict";

// Drive cleanup explicitly, without relying on when a particular JavaScript engine runs GC.
const original = globalThis.FinalizationRegistry;
const registrations = [];
let changes;
try {
    globalThis.FinalizationRegistry = class {
        constructor(cleanup) { this.cleanup = cleanup; }
        register(target, counts) { registrations.push(() => this.cleanup(counts)); }
        unregister() { throw new Error("An idle watch must reuse its cleanup registration"); }
    };
    changes = await import("../dist/changes.js");
} finally {
    globalThis.FinalizationRegistry = original;
}

const { changesOf, __vmfWatching } = changes;
const first = changesOf({});
assert.equal(registrations.length, 0);
for (let cycle = 0; cycle < 3; cycle++) {
    const unsubscribe = first.addListener(() => {});
    assert.ok(__vmfWatching());
    unsubscribe();
    unsubscribe();
    assert.equal(__vmfWatching(), false);
    first.start();
    first.start();
    assert.ok(__vmfWatching());
    first.stop();
    assert.equal(__vmfWatching(), false);
}
assert.equal(registrations.length, 1);

// Simulate abandoning an active listener and recording while another object is still observed.
const lateUnsubscribe = first.addListener(() => {});
first.start();
const second = changesOf({});
const unsubscribe = second.addListener(() => {});
assert.equal(registrations.length, 2);
registrations[0]();
lateUnsubscribe();
assert.ok(__vmfWatching());
unsubscribe();
assert.equal(__vmfWatching(), false);
registrations[1]();
const third = changesOf({});
third.start();
assert.ok(__vmfWatching());
third.stop();
assert.equal(__vmfWatching(), false);

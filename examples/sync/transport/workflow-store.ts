import { createHash } from "node:crypto";
import { existsSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";
import { pathToFileURL } from "node:url";
import { marshaller } from "@mihosoft/vmf-grpc";
import { JournalConflict } from "@mihosoft/vmf-runtime";
import type { ClientStore, JournalCheckpoint, JournalClientState } from "@mihosoft/vmf-sync";
import { JournalPacket, ModelSnapshot as Transport } from "./probe/transport/model.g.js";
import { Workflow, WorkflowCheckpoint, ModelSnapshot } from "./workflow/probe/workflow/model.g.js";

const limits = { maxBytes: 4 * 1024 * 1024 };
export const wire = marshaller(JournalPacket, Transport.registry, limits);
export const response = marshaller(WorkflowCheckpoint, ModelSnapshot.registry, limits);

export function fromWire(packet: WorkflowCheckpoint): JournalCheckpoint<Workflow> {
    const { model, version, root, checkpoint, sequence, state } = packet;
    if (!model || !root || !checkpoint || sequence === null || !state || !Number.isSafeInteger(Number(sequence))) {
        throw new TypeError("Incomplete or out-of-range checkpoint");
    }
    return { model, version, root, checkpoint, sequence: Number(sequence), state };
}

function checksum(data: Uint8Array, pending: string | null): Buffer {
    const size = Buffer.alloc(8);
    size.writeBigUInt64BE(BigInt(data.length));
    const hash = createHash("sha256").update(size).update(data).update(Buffer.from([pending === null ? 0 : 1]));
    if (pending !== null) hash.update(pending, "utf8");
    return hash.digest();
}

/** One store per editor. Opening the existing file with mode=rw prevents silent replacement. */
export class WorkflowStore {
    #revision = -1;
    get revision(): number { return this.#revision; }

    constructor(private readonly file: string) {}

    load(): JournalClientState<Workflow> | null {
        if (this.#revision !== -1) throw new Error("Use one store per session");
        if (!existsSync(this.file)) {
            this.#revision = 0;
            return null;
        }
        const db = new DatabaseSync(this.file, { readOnly: true });
        try {
            const row = db.prepare("SELECT revision, snapshot, pending, digest FROM client WHERE slot = 1").get();
            if (!row) throw new Error("Missing client record");
            const { revision, snapshot, pending, digest } = row;
            if (typeof revision !== "number" || !Number.isSafeInteger(revision) || revision < 1 ||
                !(snapshot instanceof Uint8Array) || !(digest instanceof Uint8Array) ||
                !(pending === null || typeof pending === "string") || !checksum(snapshot, pending).equals(digest)) {
                throw new Error("Damaged client record");
            }
            const checkpoint = fromWire(response.deserialize(Buffer.from(snapshot)));
            this.#revision = revision;
            return { checkpoint, pending };
        } finally {
            db.close();
        }
    }

    readonly save: ClientStore<Workflow> = (value, unresolved) => {
        if (this.#revision < 0) throw new Error("Load the client record before saving");
        const c = value.checkpoint;
        const data = response.serialize(Object.assign(new WorkflowCheckpoint(), { ...c, sequence: BigInt(c.sequence) }));
        if (value.pending !== null) wire.serialize(Object.assign(new JournalPacket(), { document: value.pending }));
        const digest = checksum(data, value.pending);
        const uri = pathToFileURL(this.file);
        uri.search = this.#revision === 0 ? "mode=rwc" : "mode=rw";
        const db = new DatabaseSync(uri.href);
        try {
            db.exec("BEGIN IMMEDIATE");
            if (this.#revision === 0) {
                db.exec(`CREATE TABLE IF NOT EXISTS client (
                    slot INTEGER PRIMARY KEY CHECK (slot = 1), revision INTEGER NOT NULL,
                    snapshot BLOB NOT NULL, pending TEXT, digest BLOB NOT NULL);
                    CREATE TABLE IF NOT EXISTS unresolved (
                    revision INTEGER PRIMARY KEY, snapshot BLOB NOT NULL, pending TEXT NOT NULL, digest BLOB NOT NULL)`);
            }
            if (unresolved) {
                const copied = db.prepare(`INSERT INTO unresolved SELECT revision, snapshot, pending, digest
                    FROM client WHERE slot = 1 AND revision = ? AND pending = ?`).run(this.#revision, unresolved.pending);
                if (copied.changes !== 1) throw new JournalConflict("The pending client record changed");
            }
            const result = this.#revision === 0
                ? db.prepare("INSERT INTO client VALUES (1, 1, ?, ?, ?) ON CONFLICT(slot) DO NOTHING")
                    .run(data, value.pending, digest)
                : db.prepare(`UPDATE client SET revision = revision + 1, snapshot = ?, pending = ?, digest = ?
                    WHERE slot = 1 AND revision = ?`).run(data, value.pending, digest, this.#revision);
            if (result.changes !== 1) throw new JournalConflict("Another client changed this database");
            db.exec("COMMIT");
            this.#revision++;
        } finally {
            db.close(); // Closing an uncommitted transaction rolls it back.
        }
    };
}

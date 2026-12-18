import { Journal } from "@mihosoft/vmf-runtime";
import { JournalSession } from "@mihosoft/vmf-sync";
import { Workflow, Activity, ModelSnapshot } from "./workflow/probe/workflow/model.g.js";

const base = Object.assign(new Workflow(), { id: "workflow" });
const journal = new Journal<Workflow>(ModelSnapshot.registry, "Workflow", 1, "cycle");
for (const [invalid, sequence] of [[base, -1], [base, NaN], [base, 1.5], [base, 2 ** 53], [new Workflow(), 0]] as const) {
    try {
        new JournalSession(journal, invalid, sequence);
        throw new Error("Accepted invalid initial checkpoint or sequence");
    } catch (error) {
        if (!(error instanceof TypeError)) throw error;
    }
}
const receiver = new JournalSession(journal, base, 40);

export function receive(request: string): string {
    let calls = 0;
    let retained: Activity | undefined;
    const respond = (model: Workflow) => {
        calls++;
        const a = model.steps.at(0), b = model.steps.at(1);
        if (a.next !== b || b.next !== a) throw new Error("Broken forward reference");
        const c = Object.assign(new Activity(), { code: "C", title: "Check", next: a });
        retained = c;
        model.steps.set(1, c);
        a.next = c;
    };
    const response = receiver.receive(request, respond);
    if (receiver.receive(request, respond) !== response || calls !== 1 || receiver.sequence !== 42) {
        throw new Error("Duplicate delivery changed the committed result");
    }
    retained!.title = "changed after reply";
    const snapshot = receiver.snapshot();
    if (snapshot.steps.at(1).title !== "Check") throw new Error("Reply callback retained the committed graph");
    snapshot.steps.at(0).title = "local";
    if (receiver.snapshot().steps.at(0).title === "local") throw new Error("Escaped snapshot");
    const proposal = receiver.prepare(w => { w.steps.at(0).title = "discard this"; });
    if (receiver.pending !== proposal) throw new Error("Lost pending request");
    receiver.reject();
    if (receiver.sequence !== 42 || receiver.pending || receiver.snapshot().steps.at(0).title === "discard this") {
        throw new Error("Rejected change was committed");
    }
    return response;
}

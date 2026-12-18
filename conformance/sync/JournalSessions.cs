using Mihosoft.Vmf.Runtime;
using Mihosoft.Vmf.Sync;
using Probe.Workflow;

internal static class JournalSessions
{
    private static readonly JournalBinding Binding = ModelSnapshot.CreateJournalBinding("Workflow");

    internal static void Verify()
    {
        var original = new Workflow { Id = "workflow" };
        var sender = new JournalSession<Workflow>(ModelSnapshot.Registry, Binding, "plan", original, 40);
        var initial = sender.Checkpoint();
        var receiver = Open(initial);
        var offline = Open(initial);
        original.Id = "external";
        Expect<ArgumentException>(() => sender.Prepare(_ => { }));
        Expect<InvalidOperationException>(sender.Reject);

        Activity? retained = null;
        var request = sender.Prepare(workflow =>
        {
            var a = new Activity { Code = "A", Title = "Pack" };
            var b = new Activity { Code = "B", Title = "Ship", Next = a };
            a.Next = b;
            workflow.Steps.Add(a);
            workflow.Steps.Add(b);
            retained = a;
        });
        retained!.Title = "external";
        Expect<InvalidOperationException>(() => sender.Recover(initial));
        Expect<InvalidOperationException>(() => sender.Receive(request));
        Expect<JournalConflictException>(() => sender.Confirm(request));
        Check(sender.Pending == request && sender.Checkpoint().State.Steps.Count == 0);

        Expect<IOException>(() => receiver.Receive(request, persist: (_, _) => throw new IOException("disk full")));
        Expect<InvalidOperationException>(() => receiver.Receive(request, persist: (_, _) => false));
        Expect<InvalidOperationException>(() => receiver.Receive(request, persist: (next, _) => receiver.Recover(next)));
        Check(receiver.Sequence == 40 && receiver.Snapshot().Steps.Count == 0);
        string reply = receiver.Receive(request, workflow =>
        {
            retained = workflow.Steps[1]!;
            retained.Title = "Dispatch";
        }, (value, document) =>
        {
            Check(receiver.Sequence == 40 && value.Sequence == 42 && document.Length > 0);
            value.State.Steps.Clear();
            return true;
        });
        retained.Title = "external";
        Check(!receiver.Recover(receiver.Checkpoint()));
        Check(receiver.Receive(request, _ => throw new Exception("Repeated edit"),
            (_, _) => throw new Exception("Repeated save")) == reply);
        Expect<JournalConflictException>(() => receiver.Receive(request + " "));
        sender.Confirm(reply);
        var latest = receiver.Checkpoint();
        Check(sender.Pending is null && !sender.Recover(latest));
        Check(offline.Recover(latest) && !offline.Recover(latest));
        latest.State.Steps[1]!.Next = null;
        Expect<JournalConflictException>(() => offline.Recover(latest));
        Expect<JournalConflictException>(() => offline.Recover(initial));
        var state = offline.Snapshot();
        Check(state.Steps[0]!.Title == "Pack" && state.Steps[1]!.Title == "Dispatch");
        Check(ReferenceEquals(state.Steps[1]!.Next, state.Steps[0]));

        var newer = latest with { State = state, Sequence = 43 };
        foreach (var bad in new[]
        {
            newer with { Model = "Other" }, newer with { Version = 2 },
            newer with { Root = "other" }, newer with { Checkpoint = "other" }
        })
        {
            Expect<JournalConflictException>(() => Open(bad));
            Expect<JournalConflictException>(() => offline.Recover(bad));
        }
        Expect<ArgumentOutOfRangeException>(() => Open(newer with { Sequence = -1 }));
        Expect<ArgumentOutOfRangeException>(() => Open(newer with { Sequence = 1L << 53 }));
        var limit = Open(newer with { Sequence = (1L << 53) - 1 });
        Expect<ArgumentOutOfRangeException>(() => limit.Prepare(w => w.Steps[0]!.Title = "Too late"));
        Check(limit.Pending is null);
        state.Steps[1]!.Code = "A";
        Expect<InvalidOperationException>(() => offline.Recover(newer));
        state.Steps[1]!.Code = "B";
        state.Steps[1]!.Next = new Activity { Code = "outside" };
        Expect<InvalidOperationException>(() => offline.Recover(newer));
        state.Id = "another";
        Expect<ArgumentException>(() => offline.Recover(newer));
        Check(offline.Sequence == 42 && !offline.Recover(sender.Checkpoint()));

        var next = offline.Prepare(w => w.Steps[0]!.Title = "Seal");
        Expect<InvalidOperationException>(() => offline.Recover(receiver.Checkpoint()));
        offline.Reject();
        Check(offline.Pending is null && !offline.Recover(receiver.Checkpoint()));
        Check(next == offline.Prepare(w => w.Steps[0]!.Title = "Seal"));
        Expect<InvalidOperationException>(() => receiver.Receive(next, persist: (_, _) => false));
        Check(receiver.Receive(request) == reply && receiver.Sequence == 42);
        offline.Confirm(sender.Receive(next));
        Check(receiver.Recover(offline.Checkpoint()) && receiver.Sequence == 43);
        Expect<JournalConflictException>(() => receiver.Receive(request));
        Console.WriteLine("C# verified journal checkpoint recovery, isolation, retry and persistence failures.");
    }

    private static JournalSession<Workflow> Open(JournalCheckpoint<Workflow> value) =>
        JournalSession<Workflow>.FromCheckpoint(ModelSnapshot.Registry, Binding, "plan", "workflow", value);

    private static void Check(bool ok)
    {
        if (!ok) throw new Exception("Unexpected journal session state.");
    }

    private static void Expect<T>(Action attempt) where T : Exception
    {
        try { attempt(); }
        catch (T) { return; }
        throw new Exception($"Expected {typeof(T).Name}.");
    }
}

using System.Text.Json.Nodes;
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

    internal static void VerifyClient(string request, string batch, string preconditions)
    {
        JournalClientState<Workflow>? active = null, archive = null;
        Action? reenter = null;
        bool fail = false;
        bool Save(JournalClientState<Workflow> next, JournalClientState<Workflow>? unresolved)
        {
            if (reenter is { } action)
            {
                reenter = null;
                next.Checkpoint.State.Steps[0]!.Title = "external";
                unresolved!.Checkpoint.State.Steps[0]!.Title = "external";
                action();
            }
            if (fail) return false;
            active = next;
            if (unresolved is not null) archive = unresolved;
            return true;
        }
        JournalSession<Workflow> OpenClient(JournalClientState<Workflow> value) =>
            JournalSession<Workflow>.OpenClient(ModelSnapshot.Registry, Binding, "plan", "workflow", value, Save);
        JournalSession<Workflow> Resume() =>
            JournalSession<Workflow>.ResumeClient(ModelSnapshot.Registry, Binding, "plan", "workflow", active!, Save);

        var original = new Workflow { Id = "workflow" };
        original.Steps.Add(new Activity { Code = "A", Title = "Pack" });
        original.Steps.Add(new Activity { Code = "B", Title = "Ship" });
        var authority = new JournalSession<Workflow>(ModelSnapshot.Registry, Binding, "plan", original, 40);
        var saved = new JournalClientState<Workflow>(authority.Checkpoint(), request);
        var reply = authority.Receive(request);
        var latest = authority.Checkpoint();
        var ordinary = Open(saved.Checkpoint);
        Expect<ArgumentNullException>(() => JournalReplayer.IsPreconditionFailure(null!));
        var document = JsonNode.Parse(request)!;
        foreach (var test in JsonNode.Parse(preconditions)!.AsArray())
        {
            document["transactions"]![0]!["operations"]![0] = test!["operation"]!.DeepClone();
            var failure = Expect<InvalidOperationException>(() => ordinary.Receive(document.ToJsonString()));
            if (test["conflict"]!.GetValue<bool>())
            {
                Check(failure is JournalConflictException && failure.InnerException is InvalidOperationException cause
                    && cause.GetType() == typeof(InvalidOperationException) && JournalReplayer.IsPreconditionFailure(cause));
            }
            else Check(failure.GetType() == typeof(InvalidOperationException) && !JournalReplayer.IsPreconditionFailure(failure));
            Check(ordinary.Sequence == 40 && !ordinary.Recover(saved.Checkpoint));
        }
        ordinary.Receive(batch);
        Check(ordinary.Sequence == 42);
        ordinary.Prepare(w => w.Steps[0]!.Title = "Next");
        Expect<InvalidOperationException>(() => ordinary.ResolvePending(latest with { Sequence = 43 }));
        Expect<ArgumentException>(() => OpenClient(saved with { Pending = batch }));
        Expect<ArgumentException>(() => OpenClient(new(latest, reply)));
        Expect<JournalConflictException>(() => OpenClient(new(latest, request)));
        fail = true;
        Expect<InvalidOperationException>(() => OpenClient(saved));
        Check(active is null);

        fail = false;
        var idle = OpenClient(saved with { Pending = null });
        fail = true;
        Expect<InvalidOperationException>(() => idle.Recover(latest));
        Check(idle.Sequence == 40 && active!.Checkpoint.Sequence == 40);
        fail = false;
        Check(idle.Recover(latest) && active!.Checkpoint.Sequence == 41);
        active!.Checkpoint.State.Steps[0]!.Title = "external";
        Check(!idle.Recover(latest));

        var client = OpenClient(saved);
        Check(client.Pending == request && client.Snapshot().Steps[0]!.Title == "Pack");
        Expect<InvalidOperationException>(() => client.Recover(latest));
        Expect<JournalConflictException>(() => client.ResolvePending(saved.Checkpoint));
        reenter = client.Reject;
        Expect<InvalidOperationException>(() => client.ResolvePending(latest));
        Check(reenter is null && client.Snapshot().Steps[0]!.Title == "Pack" && latest.State.Steps[0]!.Title == "Wrap \u03bb");
        fail = true;
        Expect<InvalidOperationException>(() => client.Confirm(reply));
        Expect<InvalidOperationException>(client.Reject);
        Expect<InvalidOperationException>(() => client.ResolvePending(latest));
        Check(client.Sequence == 40 && client.Pending == request && active!.Pending == request && archive is null);
        var resumed = Resume(); // Must work even while writes are failing.
        fail = false;
        resumed.Confirm(authority.Receive(resumed.Pending!));
        Check(active!.Checkpoint.Sequence == 41 && active.Pending is null && resumed.Snapshot().Steps[0]!.Title == "Wrap \u03bb");
        Expect<InvalidOperationException>(() => resumed.Receive(request));
        fail = true;
        Expect<InvalidOperationException>(() => resumed.Prepare(w => w.Steps[0]!.Title = "Seal"));
        Check(resumed.Pending is null && active.Pending is null);
        fail = false;
        var next = resumed.Prepare(w => w.Steps[0]!.Title = "Seal");
        Check(active.Pending == next);
        Resume().Reject();
        Check(active.Pending is null && archive is null);
        OpenClient(saved).ResolvePending(latest);
        Check(archive!.Pending == request && archive.Checkpoint.Sequence == 40);
        Check(archive.Checkpoint.State.Steps[0]!.Title == "Pack");
        Check(active.Pending is null && active.Checkpoint.Sequence == 41);
        Console.WriteLine("C# verified durable journal client recovery and unresolved request archival.");
    }

    private static JournalSession<Workflow> Open(JournalCheckpoint<Workflow> value) =>
        JournalSession<Workflow>.FromCheckpoint(ModelSnapshot.Registry, Binding, "plan", "workflow", value);

    private static void Check(bool ok)
    {
        if (!ok) throw new Exception("Unexpected journal session state.");
    }

    private static T Expect<T>(Action attempt) where T : Exception
    {
        try { attempt(); }
        catch (T failure) { return failure; }
        throw new Exception($"Expected {typeof(T).Name}.");
    }
}

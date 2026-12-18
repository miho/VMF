using Grpc.Core;
using Grpc.Net.Client;
using Mihosoft.Vmf.Grpc;
using Mihosoft.Vmf.Runtime;
using Mihosoft.Vmf.Sync;
using Probe.Workflow;
using JournalPacket = Probe.Transport.JournalPacket;
using Transport = Probe.Transport.ModelSnapshot;

using var channel = GrpcChannel.ForAddress("http://" + args[0]);
var invoker = channel.CreateCallInvoker();
var binding = ModelSnapshot.CreateJournalBinding("Workflow");
var fetch = new Method<CheckpointRequest, WorkflowCheckpoint>(MethodType.Unary, "vmf.sync.JournalSync", "GetCheckpoint",
    VmfGrpcMarshallers.ForRequest<CheckpointRequest>(ModelSnapshot.Registry),
    VmfGrpcMarshallers.ForType<WorkflowCheckpoint>(ModelSnapshot.Registry));
var exchange = new Method<JournalPacket, JournalPacket>(MethodType.DuplexStreaming, "vmf.sync.JournalSync", "Exchange",
    VmfGrpcMarshallers.ForRequest<JournalPacket>(Transport.Registry),
    VmfGrpcMarshallers.ForType<JournalPacket>(Transport.Registry));

if (args.Length >= 3)
{
    await RunDurable(args[1], args[2..]);
    return;
}

var initial = await Download();
var editor = Open(initial);
if (args.Length > 1)
{
    await Rename(editor, args[1]);
    return;
}

var offline = Open(initial);
await Rename(editor, "Bundle");
var latest = await Download();
if (latest.Sequence != initial.Sequence + 2 || editor.Recover(latest)
    || !offline.Recover(latest) || offline.Recover(latest))
    throw new InvalidOperationException("Expected exactly two missed frames.");
await Rename(offline, "Wrap");
if (!editor.Recover(await Download()) || editor.Recover(offline.Checkpoint()))
    throw new InvalidOperationException("The two editors failed to converge.");
Console.WriteLine($".NET recovered two missed frames and converged at {editor.Sequence}.");

JournalSession<Workflow> Open(JournalCheckpoint<Workflow> saved) =>
    JournalSession<Workflow>.FromCheckpoint(ModelSnapshot.Registry, binding, saved.Checkpoint, "workflow", saved);

async Task<JournalCheckpoint<Workflow>> Download()
{
    using var download = invoker.AsyncUnaryCall(fetch, null, new CallOptions(deadline: DateTime.UtcNow.AddSeconds(15)),
        new CheckpointRequest { Root = "workflow" });
    return WorkflowStore.FromWire(await download.ResponseAsync);
}

async Task Submit(JournalSession<Workflow> session)
{
    var proposal = session.Pending ?? throw new InvalidOperationException("No outstanding proposal.");
    using var call = invoker.AsyncDuplexStreamingCall(exchange, null,
        new CallOptions(deadline: DateTime.UtcNow.AddSeconds(15)));
    await call.RequestStream.WriteAsync(new JournalPacket { Document = proposal });
    await call.RequestStream.CompleteAsync();
    if (!await call.ResponseStream.MoveNext()) throw new InvalidOperationException("Missing reply.");
    var reply = call.ResponseStream.Current.Document;
    if (reply is null || await call.ResponseStream.MoveNext())
        throw new InvalidOperationException("Missing document or extra reply.");
    session.Confirm(reply);
}

async Task Rename(JournalSession<Workflow> session, string title)
{
    long start = session.Sequence;
    session.Prepare(workflow => workflow.Steps[0]!.Title = title);
    await Submit(session);
    var first = session.Snapshot().Steps[0]!;
    if (first.Title != title || first.Next?.Title != "Dispatch" || !ReferenceEquals(first.Next.Next, first)
        || session.Sequence > start + 2)
        throw new InvalidOperationException("Incorrect workflow after replay.");
    Console.WriteLine($".NET continued from checkpoint {start} and verified the cycle.");
}

async Task RunDurable(string path, string[] command)
{
    var store = new WorkflowStore(path);
    var saved = store.Load();
    JournalSession<Workflow> session;
    if (saved is null)
    {
        if (command is not (["rename", _] or ["catch-up"]))
            throw new InvalidOperationException("No local client record.");
        var first = await Download();
        session = JournalSession<Workflow>.OpenClient(ModelSnapshot.Registry, binding, first.Checkpoint,
            "workflow", new(first, null), store.Save);
    }
    else
    {
        session = JournalSession<Workflow>.ResumeClient(ModelSnapshot.Registry, binding, saved.Checkpoint.Checkpoint,
            "workflow", saved, store.Save);
    }

    switch (command)
    {
        case ["rename", var title]:
            session.Prepare(model => model.Steps[0]!.Title = title);
            await Submit(session);
            break;
        case ["retry"]:
            await Submit(session);
            break;
        case ["catch-up"]:
            if (saved is not null) session.Recover(await Download());
            break;
        case ["accept-remote", var sequence, "--revision", var revision]:
            RequirePending(revision);
            var latest = await Download();
            if (latest.Sequence != long.Parse(sequence)) throw new JournalConflictException("Authority changed.");
            session.ResolvePending(latest);
            break;
        case ["reject", var inspected]:
            RequirePending(inspected);
            if (Open(session.Checkpoint()).Recover(await Download()))
                throw new JournalConflictException("Authority advanced.");
            session.Reject();
            break;
        default:
            throw new ArgumentException("Expected rename, retry, catch-up, accept-remote or reject.");
    }
    Console.WriteLine($"Committed {session.Sequence} at local revision {store.Revision}.");

    void RequirePending(string revision)
    {
        if (session.Pending is null || store.Revision != long.Parse(revision))
            throw new JournalConflictException("No pending request at the inspected revision.");
    }
}

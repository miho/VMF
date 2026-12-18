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
    JournalSession<Workflow>.FromCheckpoint(ModelSnapshot.Registry, binding, initial.Checkpoint, "workflow", saved);

async Task<JournalCheckpoint<Workflow>> Download()
{
    using var download = invoker.AsyncUnaryCall(fetch, null, new CallOptions(deadline: DateTime.UtcNow.AddSeconds(15)),
        new CheckpointRequest { Root = "workflow" });
    var saved = await download.ResponseAsync;
    if (saved.Model is null || saved.Root is null || saved.Checkpoint is null ||
        saved.Sequence is not long sequence || saved.State is null)
        throw new InvalidOperationException("Incomplete checkpoint.");
    return new(saved.Model, saved.Version, saved.Root, saved.Checkpoint, sequence, saved.State);
}

async Task Rename(JournalSession<Workflow> session, string title)
{
    long start = session.Sequence;
    string proposal = session.Prepare(workflow => workflow.Steps[0]!.Title = title);
    using var call = invoker.AsyncDuplexStreamingCall(exchange, null,
        new CallOptions(deadline: DateTime.UtcNow.AddSeconds(15)));
    await call.RequestStream.WriteAsync(new JournalPacket { Document = proposal });
    await call.RequestStream.CompleteAsync();
    if (!await call.ResponseStream.MoveNext()) throw new InvalidOperationException("Missing reply.");
    var reply = call.ResponseStream.Current.Document;
    if (reply is null || await call.ResponseStream.MoveNext())
        throw new InvalidOperationException("Missing document or extra reply.");
    session.Confirm(reply);
    var first = session.Snapshot().Steps[0]!;
    if (first.Title != title || first.Next?.Title != "Dispatch" || !ReferenceEquals(first.Next.Next, first)
        || session.Sequence > start + 2)
        throw new InvalidOperationException("Incorrect workflow after replay.");
    Console.WriteLine($".NET continued from checkpoint {start} and verified the cycle.");
}

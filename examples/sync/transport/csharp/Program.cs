using Grpc.Core;
using Grpc.Net.Client;
using Mihosoft.Vmf.Grpc;
using Mihosoft.Vmf.Runtime;
using Probe.Workflow;
using JournalPacket = Probe.Transport.JournalPacket;
using Transport = Probe.Transport.ModelSnapshot;
using Activity = Probe.Workflow.Activity;

var ship = new Activity { Code = "B", Title = "Ship" };
var pack = new Activity { Code = "A", Title = "Pack", Next = ship };
var checkpoint = new Workflow { Id = "workflow", Steps = { pack, ship } };
var binding = ModelSnapshot.CreateJournalBinding("Workflow");
var proposed = ModelSnapshot.Read<Workflow>(ModelSnapshot.Write(checkpoint));
var proposal = JournalRecorder<Workflow>.RecordFrame(proposed, ModelSnapshot.Registry, binding, "plan-1", 0,
    workflow => workflow.Steps[0]!.Title = "Wrap");

var method = new Method<JournalPacket, JournalPacket>(MethodType.DuplexStreaming, "vmf.sync.JournalSync", "Exchange",
    VmfGrpcMarshallers.ForRequest<JournalPacket>(Transport.Registry),
    VmfGrpcMarshallers.ForType<JournalPacket>(Transport.Registry));
using var channel = GrpcChannel.ForAddress("http://" + args[0]);
using var call = channel.CreateCallInvoker().AsyncDuplexStreamingCall(method, null,
    new CallOptions(deadline: DateTime.UtcNow.AddSeconds(15)));
await call.RequestStream.WriteAsync(new JournalPacket { Document = JournalJson.Write(proposal) });
await call.RequestStream.CompleteAsync();
if (!await call.ResponseStream.MoveNext()) throw new InvalidOperationException("Missing reply");
var reply = JournalJson.Read(call.ResponseStream.Current.Document!);
if (reply.BaseSequence != 1 || reply.Transactions.Count != 1 || await call.ResponseStream.MoveNext())
    throw new InvalidOperationException("Unexpected journal sequence or extra reply");
var result = JournalReplayer.Replay(proposed, binding, "plan-1", reply, ModelSnapshot.Registry);
var first = result.Steps[0]!;
if (first.Title != "Wrap" || first.Next?.Title != "Dispatch" || !ReferenceEquals(first.Next.Next, first)
    || pack.Title != "Pack")
    throw new InvalidOperationException("Incorrect workflow after replay");
Console.WriteLine(".NET replayed the Python diagram edit and verified the cycle.");

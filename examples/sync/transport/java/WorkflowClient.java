import com.fasterxml.jackson.databind.ObjectMapper;
import eu.mihosoft.vmf.grpc.VmfMethodDescriptors;
import eu.mihosoft.vmf.jackson.VMFJacksonModule;
import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalRecorder;
import eu.mihosoft.vmf.runtime.core.journal.JournalReplayer;
import io.grpc.CallOptions;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.StreamObserver;
import probe.transport.JournalPacket;
import probe.workflow.Activity;
import probe.workflow.Workflow;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Send a V1 edit to an independent editor and replay the response on the proposed state. */
public final class WorkflowClient {
    public static void main(String[] args) throws Exception {
        var ship = Activity.newBuilder().withCode("B").withTitle("Ship").build();
        var pack = Activity.newBuilder().withCode("A").withTitle("Pack").withNext(ship).build();
        var base = Workflow.newBuilder().withId("workflow").withSteps(pack, ship).build();
        var binding = JournalBinding.forModel("Workflow", 1, Workflow.class);
        Workflow proposed = base.vmf().content().deepCopy();
        var proposal = JournalRecorder.recordFrame(proposed, binding, "plan-1", 0,
                workflow -> workflow.getSteps().get(0).setTitle("Wrap"));
        var json = new ObjectMapper().registerModule(
                VMFJacksonModule.newInstance(VMFJacksonModule.RUNTIME_TYPE.EXPERIMENTAL).withReferences(true));

        var codec = new VMFProtobuf(new ModelRegistry(List.of(JournalPacket.type().reflect().allTypes())));
        var method = VmfMethodDescriptors.bidiStreaming("vmf.sync.JournalSync", "Exchange",
                JournalPacket.class, JournalPacket.class, codec);
        var channel = NettyChannelBuilder.forTarget(args[0]).usePlaintext().build();
        try {
            var response = new CompletableFuture<JournalPacket>();
            var call = channel.newCall(method, CallOptions.DEFAULT.withDeadlineAfter(15, TimeUnit.SECONDS));
            var requests = ClientCalls.asyncBidiStreamingCall(call, new StreamObserver<JournalPacket>() {
                private JournalPacket packet;
                public void onNext(JournalPacket value) {
                    if (packet != null) response.completeExceptionally(new IllegalStateException("Extra reply"));
                    packet = value;
                }
                public void onError(Throwable error) { response.completeExceptionally(error); }
                public void onCompleted() {
                    if (packet == null) response.completeExceptionally(new IllegalStateException("Missing reply"));
                    else response.complete(packet);
                }
            });
            requests.onNext(JournalPacket.newBuilder().withDocument(json.writeValueAsString(proposal)).build());
            requests.onCompleted();
            var reply = json.readValue(response.get(20, TimeUnit.SECONDS).getDocument(), ChangeJournal.class);
            if (reply.baseSequence() != 1 || reply.transactions().size() != 1) throw new AssertionError("Wrong sequence");
            var result = JournalReplayer.replay(proposed, binding, "plan-1", reply);
            var first = result.getSteps().get(0);
            if (!"Wrap".equals(first.getTitle()) || !"Dispatch".equals(first.getNext().getTitle())
                    || first.getNext().getNext() != first || !"Pack".equals(pack.getTitle())) {
                throw new AssertionError("Incorrect workflow after replay");
            }
            System.out.println("Java replayed the Python diagram edit and verified the cycle.");
        } finally {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}

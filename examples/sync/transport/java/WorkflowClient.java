import eu.mihosoft.vmf.grpc.VmfMethodDescriptors;
import eu.mihosoft.vmf.jackson.VMFJournalCodec;
import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.sync.JournalCheckpoint;
import eu.mihosoft.vmf.sync.JournalSession;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.MethodDescriptor;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.StreamObserver;
import probe.transport.JournalPacket;
import probe.workflow.CheckpointRequest;
import probe.workflow.Workflow;
import probe.workflow.WorkflowCheckpoint;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Download a typed checkpoint, exchange edits and catch up a disconnected editor. */
public final class WorkflowClient {
    private final Channel channel;
    private final JournalBinding binding = JournalBinding.forModel("Workflow", 1, Workflow.class);
    private final MethodDescriptor<CheckpointRequest, WorkflowCheckpoint> fetch = VmfMethodDescriptors.unary(
            "vmf.sync.JournalSync", "GetCheckpoint", CheckpointRequest.class, WorkflowCheckpoint.class,
            new VMFProtobuf(new ModelRegistry(List.of(Workflow.type().reflect().allTypes()))));
    private final MethodDescriptor<JournalPacket, JournalPacket> exchange = VmfMethodDescriptors.bidiStreaming(
            "vmf.sync.JournalSync", "Exchange", JournalPacket.class, JournalPacket.class,
            new VMFProtobuf(new ModelRegistry(List.of(JournalPacket.type().reflect().allTypes()))));

    private WorkflowClient(Channel channel) { this.channel = channel; }

    private JournalCheckpoint<Workflow> download() {
        var saved = ClientCalls.blockingUnaryCall(channel, fetch,
                CallOptions.DEFAULT.withDeadlineAfter(15, TimeUnit.SECONDS),
                CheckpointRequest.newBuilder().withRoot("workflow").build());
        if (saved.getSequence() == null) throw new IllegalStateException("Missing checkpoint sequence");
        return new JournalCheckpoint<>(saved.getModel(), saved.getVersion(), saved.getRoot(),
                saved.getCheckpoint(), saved.getSequence(), saved.getState());
    }

    private JournalSession<Workflow> open(JournalCheckpoint<Workflow> saved) {
        return JournalSession.fromCheckpoint(binding, saved.checkpoint(), "workflow", saved,
                VMFJournalCodec::read, VMFJournalCodec::write);
    }

    private void rename(JournalSession<Workflow> session, String title) throws Exception {
        long start = session.sequence();
        String proposal = session.prepare(workflow -> workflow.getSteps().get(0).setTitle(title));
        var response = new CompletableFuture<JournalPacket>();
        var call = channel.newCall(exchange, CallOptions.DEFAULT.withDeadlineAfter(15, TimeUnit.SECONDS));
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
        requests.onNext(JournalPacket.newBuilder().withDocument(proposal).build());
        requests.onCompleted();
        session.confirm(response.get(20, TimeUnit.SECONDS).getDocument());
        var first = session.snapshot().getSteps().get(0);
        if (!title.equals(first.getTitle()) || !"Dispatch".equals(first.getNext().getTitle())
                || first.getNext().getNext() != first || session.sequence() > start + 2) {
            throw new AssertionError("Incorrect workflow after replay");
        }
        System.out.println("Java continued from checkpoint " + start + " and verified the cycle.");
    }

    private void run(String[] args) throws Exception {
        var initial = download();
        var editor = open(initial);
        if (args.length > 1) {
            rename(editor, args[1]);
            return;
        }

        var offline = open(initial);
        rename(editor, "Bundle");
        var latest = download();
        if (latest.sequence() != initial.sequence() + 2 || editor.recover(latest)
                || !offline.recover(latest) || offline.recover(latest)) {
            throw new AssertionError("Expected exactly two missed frames");
        }
        rename(offline, "Wrap");
        if (!editor.recover(download()) || editor.recover(offline.checkpoint())) {
            throw new AssertionError("The two editors failed to converge");
        }
        System.out.println("Java recovered two missed frames and converged at " + editor.sequence() + ".");
    }

    public static void main(String[] args) throws Exception {
        var channel = NettyChannelBuilder.forTarget(args[0]).usePlaintext().build();
        try {
            new WorkflowClient(channel).run(args);
        } finally {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}

import eu.mihosoft.vmf.grpc.VmfMethodDescriptors;
import eu.mihosoft.vmf.jackson.VMFJournalCodec;
import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.sync.JournalCheckpoint;
import eu.mihosoft.vmf.sync.JournalClientState;
import eu.mihosoft.vmf.sync.JournalSession;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.Grpc;
import io.grpc.ManagedChannel;
import io.grpc.MethodDescriptor;
import io.grpc.TlsChannelCredentials;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.StreamObserver;
import probe.transport.JournalPacket;
import probe.workflow.CheckpointRequest;
import probe.workflow.Workflow;
import probe.workflow.WorkflowCheckpoint;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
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
        return WorkflowStore.fromWire(saved);
    }

    private JournalSession<Workflow> open(JournalCheckpoint<Workflow> saved) {
        return JournalSession.fromCheckpoint(binding, saved.checkpoint(), "workflow", saved,
                VMFJournalCodec::read, VMFJournalCodec::write);
    }

    private void submit(JournalSession<Workflow> session) throws Exception {
        String proposal = session.pending().orElseThrow(() -> new IllegalStateException("No outstanding proposal"));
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
    }

    private void rename(JournalSession<Workflow> session, String title) throws Exception {
        long start = session.sequence();
        session.prepare(workflow -> workflow.getSteps().get(0).setTitle(title));
        submit(session);
        var first = session.snapshot().getSteps().get(0);
        if (!title.equals(first.getTitle()) || !"Dispatch".equals(first.getNext().getTitle())
                || first.getNext().getNext() != first || session.sequence() > start + 2) {
            throw new AssertionError("Incorrect workflow after replay");
        }
        System.out.println("Java continued from checkpoint " + start + " and verified the cycle.");
    }

    private void durable(String[] args) throws Exception {
        var store = new WorkflowStore(Path.of(args[1]));
        var saved = store.load();
        String action = args[2];
        JournalSession<Workflow> session;
        if (saved == null) {
            if (!(action.equals("rename") && args.length == 4 || action.equals("catch-up") && args.length == 3)) {
                throw new IllegalStateException("No local client record");
            }
            var first = download();
            session = JournalSession.openClient(binding, first.checkpoint(), "workflow",
                    new JournalClientState<>(first, null), VMFJournalCodec::read, VMFJournalCodec::write, store::save);
        } else {
            session = JournalSession.resumeClient(binding, saved.checkpoint().checkpoint(), "workflow",
                    saved, VMFJournalCodec::read, VMFJournalCodec::write, store::save);
        }

        if (action.equals("rename") && args.length == 4) {
            session.prepare(model -> model.getSteps().get(0).setTitle(args[3]));
            submit(session);
        } else if (action.equals("retry") && args.length == 3) {
            submit(session);
        } else if (action.equals("catch-up") && args.length == 3) {
            if (saved != null) session.recover(download());
        } else if (action.equals("accept-remote") && args.length == 6 && args[4].equals("--revision")) {
            requirePending(store, session, args[5]);
            var latest = download();
            if (latest.sequence() != Long.parseLong(args[3])) throw new IllegalStateException("Authority changed");
            session.resolvePending(latest);
        } else if (action.equals("reject") && args.length == 4) {
            requirePending(store, session, args[3]);
            if (open(session.checkpoint()).recover(download())) throw new IllegalStateException("Authority advanced");
            session.reject();
        } else {
            throw new IllegalArgumentException("Expected rename, retry, catch-up, accept-remote or reject");
        }
        System.out.println("Committed " + session.sequence() + " at local revision " + store.revision());
    }

    private static void requirePending(WorkflowStore store, JournalSession<Workflow> session, String revision) {
        if (session.pending().isEmpty() || store.revision() != Long.parseLong(revision)) {
            throw new IllegalStateException("No pending request at the inspected revision");
        }
    }

    private void run(String[] args) throws Exception {
        if (args.length >= 3) {
            durable(args);
            return;
        }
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

    private static ManagedChannel connect(String address, String directory) throws java.io.IOException {
        if (directory == null && address.matches("127\\.0\\.0\\.1:[0-9]+")) {
            return NettyChannelBuilder.forTarget(address).usePlaintext().build();
        }
        if (directory == null || directory.isEmpty() || !address.matches("https://[A-Za-z0-9.-]+:[0-9]+")) {
            throw new IllegalArgumentException("Provide an https://host:port address and VMF_SYNC_TLS_DIR together");
        }
        var path = Path.of(directory);
        var credentials = TlsChannelCredentials.newBuilder()
                .trustManager(path.resolve("ca.pem").toFile())
                .keyManager(path.resolve("client.pem").toFile(), path.resolve("client.key").toFile())
                .build();
        return Grpc.newChannelBuilder(address.substring("https://".length()), credentials).build();
    }

    public static void main(String[] args) throws Exception {
        if ("runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) {
            // This CLI image includes JDK TLS, NIO and one locale for SQLite's date formatter.
            System.setProperty("io.grpc.netty.shaded.io.netty.handler.ssl.noOpenSsl", "true");
            System.setProperty("io.grpc.netty.shaded.io.netty.transport.noNative", "true");
            Locale.setDefault(Locale.US);
        }
        var channel = connect(args[0], System.getenv("VMF_SYNC_TLS_DIR"));
        try {
            new WorkflowClient(channel).run(args);
        } finally {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}

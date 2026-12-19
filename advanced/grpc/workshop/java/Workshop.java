/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * If you use this software for scientific research then please cite the following publication(s):
 *
 * M. Hoffer, C. Poliwoda, & G. Wittum. (2013). Visual reflection library:
 * a framework for declarative GUI programming on the Java platform.
 * Computing and Visualization in Science, 2013, 16(4),
 * 181–192. http://doi.org/10.1007/s00791-014-0230-y
 */
package eu.mihosoft.vmf.examples.grpc;

import eu.mihosoft.vmf.grpc.VmfGrpcMarshallers;
import eu.mihosoft.vmf.grpc.VmfMethodDescriptors;
import eu.mihosoft.vmf.portable.documents.Catalog;
import eu.mihosoft.vmf.portable.documents.Item;
import eu.mihosoft.vmf.portable.documents.Section;
import eu.mihosoft.vmf.portable.documents.Tool;
import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.MethodDescriptor;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Application-owned service definitions matching workshop_service.proto. */
public final class Workshop {
    private static final String SERVICE = "vmf.workshop.Workshop";
    private static final VMFProtobuf CODEC = new VMFProtobuf(new ModelRegistry(List.of(Catalog.type().reflect().allTypes())));
    private static final MethodDescriptor<Catalog, Catalog> EDIT =
            VmfMethodDescriptors.unary(SERVICE, "Edit", Catalog.class, Catalog.class, CODEC);
    private static final MethodDescriptor<Catalog, Catalog> WATCH =
            VmfMethodDescriptors.serverStreaming(SERVICE, "Watch", Catalog.class, Catalog.class, CODEC);
    private static final MethodDescriptor<Catalog, Catalog> COLLECT =
            VmfMethodDescriptors.clientStreaming(SERVICE, "Collect", Catalog.class, Catalog.class, CODEC);
    private static final MethodDescriptor<Catalog, Catalog> EXCHANGE =
            VmfMethodDescriptors.bidiStreaming(SERVICE, "Exchange", Catalog.class, Catalog.class, CODEC);
    private static final MethodDescriptor<Item, Item> ADJUST =
            VmfMethodDescriptors.unary(SERVICE, "Adjust", Item.class, Item.class, CODEC);

    private static Tool tool(Catalog catalog) {
        if (catalog.getMain() == null || catalog.getMain().getItems().size() != 1
                || !(catalog.getFavorite() instanceof Tool)
                || catalog.getFavorite() != catalog.getMain().getItems().get(0)
                || catalog.getHighlights().size() != 2 || catalog.getHighlights().get(0) != catalog.getFavorite()
                || catalog.getHighlights().get(1) != catalog.getFavorite()) {
            throw Status.INVALID_ARGUMENT.withDescription("Expected one shared tool").asRuntimeException();
        }
        return (Tool) catalog.getFavorite();
    }

    private static Catalog edit(Catalog catalog) {
        Tool tool = tool(catalog);
        tool.setSize(tool.getSize() + 1);
        return catalog;
    }

    private static void respond(Catalog request, StreamObserver<Catalog> replies, int count) {
        try {
            for (int i = 0; i < count; i++) replies.onNext(edit(request));
            replies.onCompleted();
        } catch (StatusRuntimeException invalid) {
            replies.onError(invalid);
        }
    }

    private static ServerServiceDefinition service() {
        return ServerServiceDefinition.builder(SERVICE)
                .addMethod(EDIT, ServerCalls.asyncUnaryCall((request, replies) -> respond(request, replies, 1)))
                .addMethod(WATCH, ServerCalls.asyncServerStreamingCall((request, replies) -> respond(request, replies, 2)))
                .addMethod(COLLECT, ServerCalls.asyncClientStreamingCall(replies -> stream(replies, false)))
                .addMethod(EXCHANGE, ServerCalls.asyncBidiStreamingCall(replies -> stream(replies, true)))
                .addMethod(ADJUST, ServerCalls.asyncUnaryCall((item, replies) -> {
                    if (!(item instanceof Tool)) {
                        replies.onError(Status.INVALID_ARGUMENT.withDescription("Expected a tool").asRuntimeException());
                        return;
                    }
                    Tool tool = (Tool) item;
                    tool.setSize(tool.getSize() + 1);
                    replies.onNext(tool);
                    replies.onCompleted();
                }))
                .build();
    }

    private static StreamObserver<Catalog> stream(StreamObserver<Catalog> replies, boolean duplex) {
        return new StreamObserver<>() {
            private Catalog last;
            private int sum;
            private boolean rejected;

            public void onNext(Catalog catalog) {
                if (rejected) return;
                try {
                    if (duplex) replies.onNext(edit(catalog));
                    else {
                        sum += tool(catalog).getSize();
                        last = catalog;
                    }
                } catch (StatusRuntimeException invalid) {
                    rejected = true;
                    replies.onError(invalid);
                }
            }

            public void onError(Throwable error) { /* The caller has already cancelled. */ }

            public void onCompleted() {
                if (rejected) return;
                if (!duplex) {
                    if (last == null) {
                        replies.onError(Status.INVALID_ARGUMENT.withDescription("Empty stream").asRuntimeException());
                        return;
                    }
                    tool(last).setSize(sum);
                    replies.onNext(last);
                }
                replies.onCompleted();
            }
        };
    }

    private static Catalog request(int size) {
        Tool tool = Tool.newBuilder().withSize(size).build();
        Section section = Section.newBuilder().withItems(tool).build();
        return Catalog.newBuilder().withMain(section).withFavorite(tool).withHighlights(tool, tool)
                .withActive(false).withCount(0).withOptional(0).withSerial(9007199254740993L).withRatio(-0.0).build();
    }

    private static void verify(Catalog catalog, int size) {
        if (tool(catalog).getSize() != size || catalog.isActive() || catalog.getCount() != 0
                || !Integer.valueOf(0).equals(catalog.getOptional()) || catalog.getSerial() != 9007199254740993L
                || Double.compare(catalog.getRatio(), -0.0) != 0) throw new AssertionError("Wrong result");
    }

    private static final class Replies implements StreamObserver<Catalog> {
        final CompletableFuture<List<Catalog>> done = new CompletableFuture<>();
        private final List<Catalog> results = new ArrayList<>();
        public void onNext(Catalog result) { results.add(result); }
        public void onError(Throwable cause) { done.completeExceptionally(cause); }
        public void onCompleted() { done.complete(results); }

        void expect(int... sizes) throws Exception {
            List<Catalog> values = done.get(15, TimeUnit.SECONDS);
            if (values.size() != sizes.length) throw new AssertionError("Wrong response count");
            for (int i = 0; i < sizes.length; i++) verify(values.get(i), sizes[i]);
        }
    }

    private static void check(Channel channel) throws Exception {
        CallOptions options = CallOptions.DEFAULT.withDeadlineAfter(15, TimeUnit.SECONDS);
        verify(ClientCalls.blockingUnaryCall(channel, EDIT, options, request(17)), 18);
        var updates = ClientCalls.blockingServerStreamingCall(channel, WATCH, options, request(17));
        verify(updates.next(), 18);
        verify(updates.next(), 19);
        if (updates.hasNext()) throw new AssertionError("Extra update");

        var total = new Replies();
        var input = ClientCalls.asyncClientStreamingCall(channel.newCall(COLLECT, options), total);
        input.onNext(request(17));
        input.onNext(request(23));
        input.onCompleted();
        total.expect(40);

        var changes = new Replies();
        var duplex = ClientCalls.asyncBidiStreamingCall(channel.newCall(EXCHANGE, options), changes);
        duplex.onNext(request(17));
        duplex.onNext(request(23));
        duplex.onCompleted();
        changes.expect(18, 24);

        Item item = ClientCalls.blockingUnaryCall(channel, ADJUST, options, request(17).getFavorite());
        if (((Tool) item).getSize() != 18) throw new AssertionError("Invalid Item variant");
        System.out.println("Java client verified all four RPC shapes and the declared Item variant.");
    }

    public static void main(String[] args) throws Exception {
        if ("serve".equals(args[0])) {
            var server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
                    .addService(VmfGrpcMarshallers.forServer(service())).build().start();
            try {
                Files.writeString(Path.of(args[1]), Integer.toString(server.getPort()));
                System.in.read();
            } finally {
                server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
            }
        } else {
            var channel = NettyChannelBuilder.forTarget(args[1]).usePlaintext().build();
            try { check(channel); }
            finally { channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
        }
    }
}

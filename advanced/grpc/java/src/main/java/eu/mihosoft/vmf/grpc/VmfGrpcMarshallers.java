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
package eu.mihosoft.vmf.grpc;

import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.runtime.core.VObject;
import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.ServerServiceDefinition;
import io.grpc.StatusRuntimeException;
import io.grpc.Status;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/** Bind a declared VMF root to a single self-contained gRPC message. */
public final class VmfGrpcMarshallers {
    private VmfGrpcMarshallers() {}

    private static final class InvalidSnapshot extends StatusRuntimeException {
        private static final long serialVersionUID = 1L;
        InvalidSnapshot(Throwable cause) {
            super(Status.INVALID_ARGUMENT.withDescription("Invalid VMF Protobuf snapshot").withCause(cause));
        }
    }

    /**
     * Bind a server so malformed VMF requests reach the client as INVALID_ARGUMENT.
     * Decode inside the listener since gRPC otherwise handles parser failures before interceptors.
     * A rejected streaming request cancels the handler without completing a partial aggregate.
     */
    public static ServerServiceDefinition forServer(ServerServiceDefinition service) {
        return ServerInterceptors.intercept(ServerInterceptors.useInputStreamMessages(service), new ServerInterceptor() {
            @Override
            public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata headers,
                                                               ServerCallHandler<Q, R> next) {
                return new ForwardingServerCallListener.SimpleForwardingServerCallListener<Q>(
                        next.startCall(call, headers)) {
                    private boolean rejected;

                    @Override public void onMessage(Q message) {
                        if (rejected) return;
                        try {
                            super.onMessage(message);
                        } catch (InvalidSnapshot failure) {
                            rejected = true;
                            call.close(failure.getStatus(), new Metadata());
                            super.onCancel();
                        }
                    }

                    @Override public void onHalfClose() { if (!rejected) super.onHalfClose(); }
                    @Override public void onReady() { if (!rejected) super.onReady(); }
                    @Override public void onComplete() { if (!rejected) super.onComplete(); }
                    @Override public void onCancel() { if (!rejected) super.onCancel(); }
                };
            }
        });
    }

    /** The declared type determines the wire layout even when sending a subtype. */
    public static <T extends VObject> MethodDescriptor.Marshaller<T> forType(Class<T> type, VMFProtobuf codec) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(codec, "codec");
        return new MethodDescriptor.Marshaller<>() {
            @Override
            public InputStream stream(T value) {
                return new ByteArrayInputStream(codec.write(type, value));
            }

            @Override
            public T parse(InputStream input) {
                try {
                    return codec.readFrom(type, input);
                } catch (IllegalArgumentException ex) {
                    throw new InvalidSnapshot(ex);
                } catch (IOException ex) {
                    throw Status.INTERNAL.withDescription("Cannot read VMF Protobuf snapshot")
                            .withCause(ex).asRuntimeException();
                }
            }
        };
    }
}

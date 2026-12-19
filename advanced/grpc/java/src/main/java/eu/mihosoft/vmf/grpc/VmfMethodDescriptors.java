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
import io.grpc.MethodDescriptor;
import io.grpc.MethodDescriptor.MethodType;

/** Typed descriptors for services declared by the application, using one VMF snapshot per message. */
public final class VmfMethodDescriptors {
    private VmfMethodDescriptors() {}

    public static <Q extends VObject, R extends VObject> MethodDescriptor<Q, R> unary(
            String service, String method, Class<Q> request, Class<R> response, VMFProtobuf codec) {
        return descriptor(MethodType.UNARY, service, method, request, response, codec);
    }

    public static <Q extends VObject, R extends VObject> MethodDescriptor<Q, R> serverStreaming(
            String service, String method, Class<Q> request, Class<R> response, VMFProtobuf codec) {
        return descriptor(MethodType.SERVER_STREAMING, service, method, request, response, codec);
    }

    public static <Q extends VObject, R extends VObject> MethodDescriptor<Q, R> clientStreaming(
            String service, String method, Class<Q> request, Class<R> response, VMFProtobuf codec) {
        return descriptor(MethodType.CLIENT_STREAMING, service, method, request, response, codec);
    }

    public static <Q extends VObject, R extends VObject> MethodDescriptor<Q, R> bidiStreaming(
            String service, String method, Class<Q> request, Class<R> response, VMFProtobuf codec) {
        return descriptor(MethodType.BIDI_STREAMING, service, method, request, response, codec);
    }

    private static <Q extends VObject, R extends VObject> MethodDescriptor<Q, R> descriptor(
            MethodType kind, String service, String method, Class<Q> request, Class<R> response, VMFProtobuf codec) {
        if (service.isBlank() || service.contains("/") || method.isBlank() || method.contains("/")) {
            throw new IllegalArgumentException("Expected a qualified service name and a separate method name");
        }
        return MethodDescriptor.<Q, R>newBuilder()
                .setType(kind)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(service, method))
                .setRequestMarshaller(VmfGrpcMarshallers.forType(request, codec))
                .setResponseMarshaller(VmfGrpcMarshallers.forType(response, codec))
                .build();
    }
}

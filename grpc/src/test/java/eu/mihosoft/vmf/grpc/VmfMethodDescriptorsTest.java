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
import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import eu.mihosoft.vmf.runtime.core.VObject;
import io.grpc.MethodDescriptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

import static org.junit.Assert.*;

public class VmfMethodDescriptorsTest {
    private final VMFProtobuf codec = new VMFProtobuf(new ModelRegistry(List.of())).withLimits(4, 10);

    @Test
    public void preservesRouteAndCallShape() {
        var root = VObject.class;
        var descriptors = List.of(
                VmfMethodDescriptors.unary("test.Service", "Edit", root, root, codec),
                VmfMethodDescriptors.serverStreaming("test.Service", "Edit", root, root, codec),
                VmfMethodDescriptors.clientStreaming("test.Service", "Edit", root, root, codec),
                VmfMethodDescriptors.bidiStreaming("test.Service", "Edit", root, root, codec));
        var shapes = List.of(MethodDescriptor.MethodType.UNARY, MethodDescriptor.MethodType.SERVER_STREAMING,
                MethodDescriptor.MethodType.CLIENT_STREAMING, MethodDescriptor.MethodType.BIDI_STREAMING);
        for (int i = 0; i < shapes.size(); i++) {
            assertEquals("test.Service/Edit", descriptors.get(i).getFullMethodName());
            assertEquals(shapes.get(i), descriptors.get(i).getType());
        }
        assertThrows(IllegalArgumentException.class, () ->
                VmfMethodDescriptors.unary("/test.Service", "Edit", root, root, codec));
    }

    @Test
    public void respectsCodecLimitBeforeResolvingAnyTypes() {
        var parser = VmfGrpcMarshallers.forType(VObject.class, codec);
        var input = new ByteArrayInputStream(new byte[64]);
        var failure = assertThrows(StatusRuntimeException.class, () -> parser.parse(input));
        assertEquals(Status.Code.INVALID_ARGUMENT, failure.getStatus().getCode());
        assertTrue(failure.getCause().getMessage().contains("size limit"));
        assertEquals(59, input.available());

        var broken = new InputStream() {
            @Override public int read() throws IOException { throw new IOException("closed"); }
        };
        var error = assertThrows(StatusRuntimeException.class, () -> parser.parse(broken));
        assertEquals(Status.Code.INTERNAL, error.getStatus().getCode());
        assertTrue(error.getCause() instanceof IOException);
    }
}

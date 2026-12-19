import type { MethodDefinition } from "@grpc/grpc-js";
import { SnapshotProtobuf, type ModelConstructor, type ProtobufOptions, type SnapshotRegistry } from "@mihosoft/vmf-runtime";

/** Both sides use the declared message type, even when a value has a more specific runtime type. */
export interface Marshaller<T extends object> {
    readonly serialize: (message: T) => Buffer;
    readonly deserialize: (data: Buffer) => T;
}

export function marshaller<T extends object>(type: ModelConstructor<T>, registry: SnapshotRegistry,
                                             options: ProtobufOptions = {}): Marshaller<T> {
    const limits = { ...options };
    const writer = { ...limits, declaredType: type };
    return {
        serialize(message) {
            const data = SnapshotProtobuf.write(message, registry, writer);
            return Buffer.from(data.buffer, data.byteOffset, data.byteLength);
        },
        deserialize: data => SnapshotProtobuf.read(data, type, registry, limits),
    };
}

/** A grpc-js definition for a generic client or server. The transport owns framing and streaming. */
export function methodDefinition<Q extends object, R extends object>(
    path: string, request: Marshaller<Q>, response: Marshaller<R>,
    streams: { requestStream?: boolean; responseStream?: boolean } = {},
): MethodDefinition<Q, R> {
    return {
        path,
        requestStream: streams.requestStream ?? false,
        responseStream: streams.responseStream ?? false,
        requestSerialize: request.serialize,
        requestDeserialize: request.deserialize,
        responseSerialize: response.serialize,
        responseDeserialize: response.deserialize,
    };
}

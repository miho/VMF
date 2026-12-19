# VMF gRPC for Node.js

This optional snapshot adapter binds VMF models to `@grpc/grpc-js` clients and servers.
Use matching builds of `@mihosoft/vmf-grpc` and `@mihosoft/vmf-runtime` with grpc-js 1.14.
Generate the model and schema from the same declarations and `vmf-wire.lock`.

```ts
import { marshaller, methodDefinition } from "@mihosoft/vmf-grpc";
import { Catalog, ModelSnapshot } from "./model.g.js";

const catalog = marshaller(Catalog, ModelSnapshot.registry);
const service = {
    edit: methodDefinition("/vmf.workshop.Workshop/Edit", catalog, catalog),
    watch: methodDefinition("/vmf.workshop.Workshop/Watch", catalog, catalog, { responseStream: true }),
};
```

Pass `service` to `grpc.makeGenericClientConstructor` or `server.addService`.
Set `requestStream` for client streaming and both flags for duplex calls.
For a variant, pass the declared base class to `marshaller`. Each message carries one complete graph.
Set `maxBytes`, `maxDepth` and `references` on the marshaller independently of transport limits.

From the [VMF checkout](https://github.com/miho/VMF), run `./gradlew :vmf:stageGrpcPackages`
to create local tarballs in `core/build/grpc/packages/npm`.
Run `./gradlew :vmf:verifyGrpcPolyglot` to exercise the
[Workshop client](https://github.com/miho/VMF/blob/main/advanced/grpc/typescript/examples/workshop.mjs).
Browser applications can use the runtime's `SnapshotProtobuf` codec directly with `Uint8Array`.

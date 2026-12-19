# VMF gRPC for Python

This optional snapshot adapter provides Protobuf callbacks for grpcio and grpc.aio.
Use matching builds of `mihosoft-vmf-grpc` and `mihosoft-vmf-runtime`.
Generate the model and schema from the same declarations and `vmf-wire.lock`.

```python
import grpc
from vmf_grpc import Marshaller
from model import Catalog, ModelSnapshot

catalog = Marshaller(Catalog, ModelSnapshot.registry)
edit = channel.unary_unary("/vmf.workshop.Workshop/Edit",
                           request_serializer=catalog.serialize,
                           response_deserializer=catalog.deserialize)
handler = grpc.unary_unary_rpc_method_handler(edit_catalog,
                                              request_deserializer=catalog.deserialize,
                                              response_serializer=catalog.serialize)
```

Supply your channel and service implementation. The same callbacks work with streaming
methods and asynchronous channels and handlers. For a variant, pass the declared base class.
Each message carries one complete graph. Configure `max_bytes`, `max_depth` and `references`
on the marshaller independently of transport limits.

From the [VMF checkout](https://github.com/miho/VMF), run `./gradlew :vmf:stageGrpcPackages`
to build both wheels in `core/build/grpc/packages/pypi`.
Run `./gradlew :vmf:verifyGrpcPolyglot` to exercise the
[Workshop client](https://github.com/miho/VMF/blob/main/advanced/grpc/python/examples/workshop.py).

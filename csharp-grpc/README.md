# Mihosoft.Vmf.Grpc

Use a generated VMF model as a gRPC message. Generate the model and its
Protobuf schema from the same committed `vmf-wire.lock`.

```csharp
using Grpc.Core;
using Mihosoft.Vmf.Grpc;

var catalog = VmfGrpcMarshallers.ForType<Catalog>(ModelSnapshot.Registry);
var edit = new Method<Catalog, Catalog>(MethodType.Unary,
    "vmf.workshop.Workshop", "Edit", catalog, catalog);
```

The host supplies the client or server transport. Each message contains one
complete snapshot with independent reference IDs. See the
[Protobuf and gRPC guide](https://github.com/miho/VMF/blob/main/docs/protobuf-and-grpc.md).

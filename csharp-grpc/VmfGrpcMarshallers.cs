using System.Buffers;
using Grpc.Core;
using Mihosoft.Vmf.Runtime;

namespace Mihosoft.Vmf.Grpc;

/// <summary>Bind one declared VMF root type to a self-contained gRPC message.</summary>
public static class VmfGrpcMarshallers
{
    /// <summary>The declared type determines the wire layout even when sending a subtype.</summary>
    public static Marshaller<T> ForType<T>(SnapshotRegistry registry, ReferenceMode references = ReferenceMode.Ids,
        int maxBytes = SnapshotProtobuf.DefaultMaxBytes, int maxDepth = SnapshotProtobuf.DefaultMaxDepth) where T : class
    {
        ArgumentNullException.ThrowIfNull(registry);
        if (!Enum.IsDefined(references)) throw new ArgumentOutOfRangeException(nameof(references));
        if (maxBytes <= 0) throw new ArgumentOutOfRangeException(nameof(maxBytes));
        if (maxDepth is <= 0 or > 256) throw new ArgumentOutOfRangeException(nameof(maxDepth));

        return Marshallers.Create<T>((value, context) =>
        {
            SnapshotProtobuf.WriteTo(context.GetBufferWriter(), value, typeof(T), registry, references, maxBytes, maxDepth);
            context.Complete();
        }, context =>
        {
            var data = context.PayloadAsReadOnlySequence();
            // Check before coalescing a fragmented transport buffer.
            if (data.Length > maxBytes) throw new InvalidDataException("Protobuf size limit exceeded.");
            return SnapshotProtobuf.Read<T>(data.IsSingleSegment ? data.First : data.ToArray(),
                registry, references, maxBytes, maxDepth);
        });
    }
}

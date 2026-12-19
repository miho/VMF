using System.Buffers;
using Eu.Mihosoft.Vmf.Portable.Documents;
using Grpc.Core;
using Mihosoft.Vmf.Grpc;
using Mihosoft.Vmf.Runtime;

// Exercise gRPC's contextual API directly. A transport may split a message anywhere.
internal static class MarshallerChecks
{
    internal static void Run(Catalog original)
    {
        var registry = ModelSnapshot.Registry;
        byte[] bytes = SnapshotProtobuf.Write(original, registry);
        var codec = VmfGrpcMarshallers.ForType<Catalog>(registry, maxBytes: bytes.Length);
        var output = new Output();
        codec.ContextualSerializer(original, output);
        if (!output.Completed || !output.Bytes.WrittenSpan.SequenceEqual(bytes))
            throw new InvalidDataException("Contextual writer changed the snapshot");

        for (int split = 1; split < bytes.Length; split++)
        {
            var first = new Segment(bytes.AsMemory(0, split));
            var last = first.Append(bytes.AsMemory(split));
            var input = new Input(new ReadOnlySequence<byte>(first, 0, last, last.Memory.Length));
            var copy = codec.ContextualDeserializer(input);
            if (copy.Favorite is not Tool { Size: 17 } || !ReferenceEquals(copy.Favorite, copy.Main!.Items[0]))
                throw new InvalidDataException("Fragmented snapshot lost identity");
        }

        var limited = VmfGrpcMarshallers.ForType<Catalog>(registry, maxBytes: bytes.Length - 1);
        var partial = new Output();
        Reject(() => limited.ContextualSerializer(original, partial));
        if (partial.Completed) throw new InvalidDataException("Completed an oversized snapshot");
        Reject(() => limited.ContextualDeserializer(new Input(new ReadOnlySequence<byte>(bytes))));
        Reject(() => codec.ContextualDeserializer(new Input(new ReadOnlySequence<byte>(new byte[] { 0x80 }))));
        if (ModelSnapshot.Reflection.Reflect(original).FindProperty("count")?.DefaultValue is not 0
            || !SnapshotSchema.Generate<Catalog>(registry).Contains("Catalog", StringComparison.Ordinal))
            throw new InvalidDataException("Generated metadata unavailable");
        Console.WriteLine($".NET verified {bytes.Length - 1} buffer splits, limits, defaults and schema.");
    }

    private static void Reject(Action action)
    {
        try { action(); }
        catch (InvalidDataException) { return; }
        throw new InvalidDataException("Accepted a malformed or oversized snapshot");
    }

    private sealed class Output : SerializationContext
    {
        internal readonly ArrayBufferWriter<byte> Bytes = new();
        internal bool Completed;
        public override IBufferWriter<byte> GetBufferWriter() => Bytes;
        public override void Complete() => Completed = true;
        public override void Complete(byte[] payload) => throw new NotSupportedException();
    }

    private sealed class Input(ReadOnlySequence<byte> data) : DeserializationContext
    {
        public override int PayloadLength => checked((int)data.Length);
        public override ReadOnlySequence<byte> PayloadAsReadOnlySequence() => data;
        public override byte[] PayloadAsNewBuffer() => throw new NotSupportedException();
    }

    private sealed class Segment : ReadOnlySequenceSegment<byte>
    {
        public Segment(ReadOnlyMemory<byte> data) => Memory = data;
        internal Segment Append(ReadOnlyMemory<byte> data)
        {
            var tail = new Segment(data) { RunningIndex = RunningIndex + Memory.Length };
            Next = tail;
            return tail;
        }
    }
}

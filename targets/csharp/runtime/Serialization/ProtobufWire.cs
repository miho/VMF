using System.Buffers;
using System.Buffers.Binary;
using System.Text;

namespace Mihosoft.Vmf.Runtime;

/// <summary>Wire primitives for the Protobuf snapshot format. Slices share their original input.</summary>
internal static class ProtobufWire
{
    internal const int Ref = 2045, Id = 2046, Cleared = 2047;
    internal const int Varint = 0, Fixed64 = 1, Bytes = 2, Fixed32 = 5;
    private static readonly UTF8Encoding Utf8 = new(false, true);

    internal static int Encoding(string kind) => kind switch
    {
        "boolean" or "int8" or "int16" or "int32" or "int64" or "char" => Varint,
        "float32" => Fixed32,
        "float64" => Fixed64,
        _ when kind.StartsWith("enum:", StringComparison.Ordinal) => Varint,
        _ => Bytes,
    };

    internal static void Require(bool valid, string message)
    {
        if (!valid) throw new InvalidDataException(message);
    }

    internal sealed class Output(int limit, int depth, IBufferWriter<byte>? destination = null)
    {
        // Only nested length-delimited fields need a private staging buffer.
        private readonly ArrayBufferWriter<byte>? buffer = destination == null ? new() : null;
        private IBufferWriter<byte> Writer => destination ?? buffer!;
        private int written;

        private void Commit(int count)
        {
            Writer.Advance(count);
            written += count;
        }

        private Span<byte> Reserve(int count)
        {
            Require(count <= limit - written, "Protobuf size limit exceeded.");
            return Writer.GetSpan(count)[..count];
        }

        internal Output Child(bool message = true)
        {
            Require(!message || depth > 1, "Protobuf depth limit exceeded.");
            return new(limit - written, message ? depth - 1 : depth);
        }

        internal byte[] ToArray() => buffer!.WrittenSpan.ToArray();

        internal void UInt(ulong value)
        {
            do
            {
                byte part = (byte)(value & 127);
                value >>= 7;
                Reserve(1)[0] = value == 0 ? part : (byte)(part | 128);
                Commit(1);
            } while (value != 0);
        }

        internal void Zigzag(long value) => UInt(unchecked((ulong)((value << 1) ^ (value >> 63))));
        internal void Tag(int number, int wire) => UInt(((ulong)number << 3) | (uint)wire);

        internal void Word(uint bits)
        {
            BinaryPrimitives.WriteUInt32LittleEndian(Reserve(4), bits);
            Commit(4);
        }

        internal void Wide(ulong bits)
        {
            BinaryPrimitives.WriteUInt64LittleEndian(Reserve(8), bits);
            Commit(8);
        }

        internal void Text(string text)
        {
            int length = Utf8.GetByteCount(text);
            UInt((ulong)length);
            Utf8.GetBytes(text, Reserve(length));
            Commit(length);
        }

        internal void Message(int number, Output nested)
        {
            Tag(number, Bytes);
            int length = nested.written;
            UInt((ulong)length);
            nested.buffer!.WrittenSpan.CopyTo(Reserve(length));
            Commit(length);
        }
    }

    internal sealed class Input(ReadOnlyMemory<byte> data, int depth)
    {
        private int position;
        internal bool More => position < data.Length;
        internal int Depth => depth;

        private ReadOnlyMemory<byte> Take(int length)
        {
            Require(length >= 0 && length <= data.Length - position, "Truncated Protobuf field.");
            var slice = data.Slice(position, length);
            position += length;
            return slice;
        }

        internal ulong UInt()
        {
            ulong result = 0;
            for (int shift = 0; shift < 64; shift += 7)
            {
                Require(More, "Truncated varint.");
                byte b = data.Span[position++];
                Require(shift < 63 || b <= 1, "Varint overflow.");
                result |= (ulong)(b & 127) << shift;
                if (b < 128) return result;
            }
            throw new InvalidDataException("Invalid varint.");
        }

        internal long Zigzag()
        {
            ulong encoded = UInt();
            return (long)(encoded >> 1) ^ -(long)(encoded & 1);
        }

        internal (int Number, int Wire) Tag()
        {
            ulong value = UInt();
            int wire = (int)(value & 7);
            Require(value is >= 8 and <= uint.MaxValue && wire is Varint or Fixed64 or Bytes or Fixed32,
                "Invalid Protobuf tag or unsupported group.");
            return ((int)(value >> 3), wire);
        }

        internal uint Word() => BinaryPrimitives.ReadUInt32LittleEndian(Take(4).Span);
        internal ulong Wide() => BinaryPrimitives.ReadUInt64LittleEndian(Take(8).Span);
        private ReadOnlyMemory<byte> Block() => Take(checked((int)UInt()));
        internal string Text() => Utf8.GetString(Block().Span);

        internal Input Child(bool message = true)
        {
            Require(!message || depth > 1, "Protobuf depth limit exceeded.");
            return new(Block(), message ? depth - 1 : depth);
        }

        internal void Skip(int wire)
        {
            switch (wire)
            {
                case Varint: UInt(); break;
                case Fixed64: Take(8); break;
                case Bytes: Block(); break;
                case Fixed32: Take(4); break;
                default: throw new InvalidDataException("Invalid wire type.");
            }
        }
    }
}

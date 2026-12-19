using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;
using Microsoft.Data.Sqlite;
using Mihosoft.Vmf.Runtime;
using Mihosoft.Vmf.Sync;
using Probe.Workflow;
using JournalPacket = Probe.Transport.JournalPacket;
using Transport = Probe.Transport.ModelSnapshot;

// The SQLite format belongs to the workflow example. Only detached VMF values cross the store boundary.
internal sealed class WorkflowStore(string path)
{
    private readonly string file = Path.GetFullPath(path);
    public long Revision { get; private set; } = -1;

    private SqliteConnection Connect(SqliteOpenMode mode)
    {
        var connection = new SqliteConnection(new SqliteConnectionStringBuilder
        {
            DataSource = file, Mode = mode, Pooling = false
        }.ToString());
        connection.Open();
        return connection;
    }

    private static byte[] Checksum(byte[] snapshot, string? pending)
    {
        Span<byte> size = stackalloc byte[8];
        BinaryPrimitives.WriteInt64BigEndian(size, snapshot.LongLength);
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        hash.AppendData(size);
        hash.AppendData(snapshot);
        hash.AppendData(new byte[] { pending is null ? (byte)0 : (byte)1 });
        if (pending is not null) hash.AppendData(Encoding.UTF8.GetBytes(pending));
        return hash.GetHashAndReset();
    }

    public static JournalCheckpoint<Workflow> FromWire(WorkflowCheckpoint saved)
    {
        if (saved.Model is null || saved.Root is null || saved.Checkpoint is null ||
            saved.Sequence is not long sequence || saved.State is null)
            throw new InvalidDataException("Incomplete checkpoint.");
        return new(saved.Model, saved.Version, saved.Root, saved.Checkpoint, sequence, saved.State);
    }

    public JournalClientState<Workflow>? Load()
    {
        if (Revision != -1) throw new InvalidOperationException("Use one store per session.");
        if (!File.Exists(file))
        {
            Revision = 0;
            return null;
        }
        using var db = Connect(SqliteOpenMode.ReadOnly);
        using var command = db.CreateCommand();
        command.CommandText = "SELECT revision, snapshot, pending, digest FROM client WHERE slot = 1";
        using var row = command.ExecuteReader();
        if (!row.Read() || row[0] is not long revision || revision < 1 || row[1] is not byte[] data ||
            row[2] is not (DBNull or string) || row[3] is not byte[] digest ||
            !Checksum(data, row[2] as string).SequenceEqual(digest))
            throw new InvalidDataException("Damaged client record.");
        var saved = FromWire(SnapshotProtobuf.Read<WorkflowCheckpoint>(data, ModelSnapshot.Registry));
        Revision = revision;
        return new(saved, row[2] as string);
    }

    public bool Save(JournalClientState<Workflow> value, JournalClientState<Workflow>? unresolved)
    {
        if (Revision < 0) throw new InvalidOperationException("Load the client record before saving.");
        var c = value.Checkpoint;
        var data = SnapshotProtobuf.Write(new WorkflowCheckpoint
        {
            Model = c.Model, Version = c.Version, Root = c.Root, Checkpoint = c.Checkpoint,
            Sequence = c.Sequence, State = c.State
        }, ModelSnapshot.Registry, maxBytes: 4 * 1024 * 1024);
        if (value.Pending is string text)
            SnapshotProtobuf.Write(new JournalPacket { Document = text }, Transport.Registry, maxBytes: 4 * 1024 * 1024);

        using var db = Connect(Revision == 0 ? SqliteOpenMode.ReadWriteCreate : SqliteOpenMode.ReadWrite);
        using var tx = db.BeginTransaction(deferred: false);
        using var cmd = db.CreateCommand();
        cmd.Transaction = tx;
        if (Revision == 0)
        {
            cmd.CommandText = """
                CREATE TABLE IF NOT EXISTS client (
                    slot INTEGER PRIMARY KEY CHECK (slot = 1), revision INTEGER NOT NULL,
                    snapshot BLOB NOT NULL, pending TEXT, digest BLOB NOT NULL);
                CREATE TABLE IF NOT EXISTS unresolved (
                    revision INTEGER PRIMARY KEY, snapshot BLOB NOT NULL, pending TEXT NOT NULL, digest BLOB NOT NULL);
                """;
            cmd.ExecuteNonQuery();
        }
        else cmd.Parameters.AddWithValue("$revision", Revision);

        if (unresolved is not null)
        {
            cmd.CommandText = """
                INSERT INTO unresolved SELECT revision, snapshot, pending, digest FROM client
                WHERE slot = 1 AND revision = $revision AND pending = $original
                """;
            cmd.Parameters.AddWithValue("$original", unresolved.Pending!);
            if (cmd.ExecuteNonQuery() != 1) throw new JournalConflictException("The pending client record changed.");
        }
        cmd.CommandText = Revision == 0
            ? "INSERT INTO client VALUES (1, 1, $data, $pending, $digest) ON CONFLICT(slot) DO NOTHING"
            : """
              UPDATE client SET revision = revision + 1, snapshot = $data, pending = $pending, digest = $digest
              WHERE slot = 1 AND revision = $revision
              """;
        cmd.Parameters.AddWithValue("$data", data);
        cmd.Parameters.AddWithValue("$pending", (object?)value.Pending ?? DBNull.Value);
        cmd.Parameters.AddWithValue("$digest", Checksum(data, value.Pending));
        if (cmd.ExecuteNonQuery() != 1) throw new JournalConflictException("Another client changed this database.");
        tx.Commit();
        Revision++;
        return true;
    }
}

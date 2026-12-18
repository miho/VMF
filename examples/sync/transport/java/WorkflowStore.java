import eu.mihosoft.vmf.protobuf.VMFProtobuf;
import eu.mihosoft.vmf.runtime.core.ModelRegistry;
import eu.mihosoft.vmf.sync.JournalCheckpoint;
import eu.mihosoft.vmf.sync.JournalClientState;
import probe.transport.JournalPacket;
import probe.workflow.Workflow;
import probe.workflow.WorkflowCheckpoint;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

/** One instance owns the write revision for one editor. The SQLite schema is shared with the other examples. */
final class WorkflowStore {
    private static final VMFProtobuf CHECKPOINT = new VMFProtobuf(
            new ModelRegistry(List.of(Workflow.type().reflect().allTypes()))).withLimits(4 * 1024 * 1024, 100);
    private static final VMFProtobuf PACKET = new VMFProtobuf(
            new ModelRegistry(List.of(JournalPacket.type().reflect().allTypes()))).withLimits(4 * 1024 * 1024, 100);
    private final Path file;
    private long revision = -1;

    WorkflowStore(Path path) { file = path.toAbsolutePath(); }

    long revision() { return revision; }

    private Connection connect(String mode) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=" + mode);
    }

    private static byte[] checksum(byte[] data, String pending) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            hash.update(ByteBuffer.allocate(Long.BYTES).putLong(data.length).array());
            hash.update(data);
            hash.update((byte) (pending == null ? 0 : 1));
            if (pending != null) hash.update(pending.getBytes(StandardCharsets.UTF_8));
            return hash.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static JournalCheckpoint<Workflow> fromWire(WorkflowCheckpoint saved) {
        if (saved.getSequence() == null) throw new IllegalStateException("Missing checkpoint sequence");
        return new JournalCheckpoint<>(saved.getModel(), saved.getVersion(), saved.getRoot(),
                saved.getCheckpoint(), saved.getSequence(), saved.getState());
    }

    JournalClientState<Workflow> load() throws SQLException, IOException {
        if (revision != -1) throw new IllegalStateException("Use one store per session");
        if (Files.notExists(file)) {
            revision = 0;
            return null;
        }
        try (var db = connect("ro"); var query = db.createStatement();
             var row = query.executeQuery("SELECT revision, snapshot, pending, digest FROM client WHERE slot = 1"
                     + " AND typeof(revision) = 'integer' AND typeof(snapshot) = 'blob'"
                     + " AND typeof(pending) IN ('text','null') AND typeof(digest) = 'blob'")) {
            if (!row.next() || row.getLong(1) < 1) throw new IOException("Missing or damaged client record");
            byte[] data = row.getBytes(2);
            String pending = row.getString(3);
            if (!Arrays.equals(checksum(data, pending), row.getBytes(4))) throw new IOException("Damaged client record");
            var saved = fromWire(CHECKPOINT.read(WorkflowCheckpoint.class, data));
            revision = row.getLong(1);
            return new JournalClientState<>(saved, pending);
        }
    }

    void save(JournalClientState<Workflow> value, JournalClientState<Workflow> unresolved) throws IOException {
        if (revision < 0) throw new IllegalStateException("Load the client record before saving");
        var c = value.checkpoint();
        var data = CHECKPOINT.write(WorkflowCheckpoint.newBuilder().withModel(c.model()).withVersion(c.version())
                .withRoot(c.root()).withCheckpoint(c.checkpoint()).withSequence(c.sequence()).withState(c.state()).build());
        if (value.pending() != null) PACKET.write(JournalPacket.newBuilder().withDocument(value.pending()).build());

        // SQLite rolls the transaction back on close if any step fails before COMMIT.
        try (var db = connect(revision == 0 ? "rwc" : "rw"); var sql = db.createStatement()) {
            sql.execute("BEGIN IMMEDIATE");
            if (revision == 0) {
                sql.execute("CREATE TABLE IF NOT EXISTS client (slot INTEGER PRIMARY KEY CHECK (slot = 1),"
                        + " revision INTEGER NOT NULL, snapshot BLOB NOT NULL, pending TEXT, digest BLOB NOT NULL)");
                sql.execute("CREATE TABLE IF NOT EXISTS unresolved (revision INTEGER PRIMARY KEY,"
                        + " snapshot BLOB NOT NULL, pending TEXT NOT NULL, digest BLOB NOT NULL)");
            }
            if (unresolved != null) {
                try (var archive = db.prepareStatement("INSERT INTO unresolved SELECT revision, snapshot, pending, digest"
                        + " FROM client WHERE slot = 1 AND revision = ? AND pending = ?")) {
                    archive.setLong(1, revision);
                    archive.setString(2, unresolved.pending());
                    if (archive.executeUpdate() != 1) throw new IOException("The pending client record changed");
                }
            }
            try (var write = db.prepareStatement(revision == 0
                    ? "INSERT INTO client VALUES (1, 1, ?, ?, ?) ON CONFLICT(slot) DO NOTHING"
                    : "UPDATE client SET revision = revision + 1, snapshot = ?, pending = ?, digest = ?"
                            + " WHERE slot = 1 AND revision = ?")) {
                write.setBytes(1, data);
                write.setString(2, value.pending());
                write.setBytes(3, checksum(data, value.pending()));
                if (revision != 0) write.setLong(4, revision);
                if (write.executeUpdate() != 1) throw new IOException("Another client changed this database");
            }
            sql.execute("COMMIT");
            revision++;
        } catch (SQLException failure) {
            throw new IOException("Cannot save the client record", failure);
        }
    }
}

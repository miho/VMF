package probe.transport.vmfmodel;

// The journal is an existing UTF-8 JSON document. The RPC envelope has its own wire lock.
interface JournalPacket {
    String getDocument();
}

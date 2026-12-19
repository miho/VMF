/*
 * Copyright 2017-2026 Michael Hoffer <info@michaelhoffer.de>. All rights reserved.
 * Copyright 2017-2019 Goethe Center for Scientific Computing, University Frankfurt. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * If you use this software for scientific research then please cite the following publication(s):
 *
 * M. Hoffer, C. Poliwoda, & G. Wittum. (2013). Visual reflection library:
 * a framework for declarative GUI programming on the Java platform.
 * Computing and Visualization in Science, 2013, 16(4),
 * 181–192. http://doi.org/10.1007/s00791-014-0230-y
 */
package eu.mihosoft.vmf.sync;

import eu.mihosoft.vmf.runtime.core.VObject;
import eu.mihosoft.vmf.runtime.core.journal.ChangeJournal;
import eu.mihosoft.vmf.runtime.core.journal.JournalBinding;
import eu.mihosoft.vmf.runtime.core.journal.JournalRecorder;
import eu.mihosoft.vmf.runtime.core.journal.JournalReplayer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Single-writer V1 exchange with one outstanding proposal and one cached reply.
 * Supply a synchronous document codec, for example VMFJournalCodec::read and VMFJournalCodec::write.
 * Callbacks receive private graphs. Serialize access to this session on the caller's side.
 * @param <T> the model root type
 */
public final class JournalSession<T extends VObject> {
    @FunctionalInterface public interface Reader { ChangeJournal read(String document) throws IOException; }
    @FunctionalInterface public interface Writer { String write(ChangeJournal journal) throws IOException; }
    @FunctionalInterface public interface ClientStore<T extends VObject> {
        /**
         * Atomically replace the active record and archive any unresolved request.
         * @param next state to install
         * @param unresolved old checkpoint and pending request on explicit resolution, otherwise null
         * @throws IOException to abort the transition, propagated as an UncheckedIOException
         */
        void save(JournalClientState<T> next, JournalClientState<T> unresolved) throws IOException;
    }

    @FunctionalInterface public interface Persistence<T extends VObject> {
        /**
         * Save the detached result and reply before returning. Throw to abort publication.
         * @param next committed graph and position to save
         * @param reply exact reply document for the retry window
         * @throws IOException if the result cannot be saved
         */
        void save(JournalCheckpoint<T> next, String reply) throws IOException;
    }

    private static final long MAX_SEQUENCE = 9_007_199_254_740_991L;
    private final JournalBinding binding;
    private final String history;
    private final String root;
    private final Reader reader;
    private final Writer writer;
    private T model;
    private long sequence;
    private Proposal<T> pending;
    private String lastRequest;
    private String lastReply;
    private boolean busy;
    private ClientStore<T> store;

    /**
     * Start with a local committed model and its journal position.
     * @param binding stable model, object and property identities
     * @param checkpoint identifier shared by all positions in this history
     * @param state model to validate and copy
     * @param sequence committed position in the portable safe integer range
     * @param reader V1 document reader
     * @param writer matching V1 document writer
     */
    public JournalSession(JournalBinding binding, String checkpoint, T state, long sequence,
                          Reader reader, Writer writer) {
        this.binding = Objects.requireNonNull(binding);
        this.history = Objects.requireNonNull(checkpoint);
        this.reader = Objects.requireNonNull(reader);
        this.writer = Objects.requireNonNull(writer);
        if (history.isBlank() || binding.modelVersion() < 1 || binding.modelId().isBlank()) {
            throw new IllegalArgumentException("Invalid journal binding or checkpoint ID");
        }
        this.sequence = position(sequence);
        this.model = JournalReplayer.copyCheckpoint(state, binding);
        this.root = binding.id(model);
    }

    /**
     * Bootstrap with a locally chosen binding, history and root ID.
     * @param <T> the model root type
     * @param binding expected model and identity rules
     * @param checkpoint expected history identifier
     * @param root expected root ID
     * @param value snapshot and position from a trusted authority
     * @param reader V1 document reader
     * @param writer matching V1 document writer
     * @return a session with an independent copy of the validated checkpoint
     */
    public static <T extends VObject> JournalSession<T> fromCheckpoint(
            JournalBinding binding, String checkpoint, String root, JournalCheckpoint<T> value,
            Reader reader, Writer writer) {
        validate(binding, checkpoint, root, value);
        return new JournalSession<>(binding, checkpoint, value.state(), value.sequence(), reader, writer);
    }

    /**
     * Validate and persist the initial record. Use {@link #resumeClient} for an existing record.
     * @param <T> the model root type
     * @param binding expected model and identity rules
     * @param checkpoint expected history identifier
     * @param root expected root ID
     * @param saved a checkpoint and the exact pending request, or null for the request on first use
     * @param reader V1 document reader
     * @param writer matching V1 document writer
     * @param store synchronous atomic storage callback
     * @return the restored client session
     * @throws IOException if decoding the pending document fails
     * @throws UncheckedIOException if saving client state fails
     */
    public static <T extends VObject> JournalSession<T> openClient(
            JournalBinding binding, String checkpoint, String root, JournalClientState<T> saved,
            Reader reader, Writer writer, ClientStore<T> store) throws IOException {
        var client = resumeClient(binding, checkpoint, root, saved, reader, writer, store);
        client.save(client.model, client.sequence, saved.pending(), false);
        return client;
    }

    /**
     * Resume the store's current record without writing it or sending a request.
     * @param <T> the model root type
     * @param binding expected model and identity rules
     * @param checkpoint expected history identifier
     * @param root expected root ID
     * @param saved current record loaded from the store
     * @param reader V1 document reader
     * @param writer matching V1 document writer
     * @param store synchronous atomic storage callback for subsequent transitions
     * @return the restored client session
     * @throws IOException if decoding the pending document fails
     */
    public static <T extends VObject> JournalSession<T> resumeClient(
            JournalBinding binding, String checkpoint, String root, JournalClientState<T> saved,
            Reader reader, Writer writer, ClientStore<T> store) throws IOException {
        Objects.requireNonNull(store, "store");
        var client = fromCheckpoint(binding, checkpoint, root, saved.checkpoint(), reader, writer);
        if (saved.pending() != null) {
            var proposal = client.replay(client.model, client.sequence, saved.pending());
            if (proposal.sequence != client.sequence + 1) {
                throw new IllegalArgumentException("A pending proposal needs exactly one frame");
            }
            client.pending = proposal;
        }
        client.store = store;
        return client;
    }

    private void save(T state, long at, String proposal, boolean archive) {
        if (store == null) return;
        var next = new JournalClientState<>(detached(state, at), proposal);
        var unresolved = archive ? new JournalClientState<>(checkpoint(), pending.document) : null;
        try {
            store.save(next, unresolved);
        } catch (IOException failure) {
            throw new UncheckedIOException("Client persistence failed", failure);
        }
    }

    private static void validate(JournalBinding binding, String history, String root, JournalCheckpoint<?> value) {
        if (!binding.modelId().equals(value.model()) || binding.modelVersion() != value.version()
                || !history.equals(value.checkpoint()) || !root.equals(value.root())) {
            throw new JournalConflictException("Checkpoint belongs to another journal or root");
        }
        position(value.sequence());
        if (value.state() == null || !root.equals(binding.id(value.state()))) {
            throw new IllegalArgumentException("Invalid checkpoint root");
        }
    }

    // Keep sequence numbers exact in every target, including JavaScript.
    private static long position(long value) {
        if (value < 0 || value > MAX_SEQUENCE) throw new IllegalArgumentException("Invalid journal sequence");
        return value;
    }

    /** @return the committed journal position */
    public long sequence() { return sequence; }

    /** @return the exact document to resend after an ambiguous failure, if any */
    public Optional<String> pending() { return Optional.ofNullable(pending).map(p -> p.document); }

    /** @return a detached copy of the committed graph */
    public T snapshot() { return JournalReplayer.copyCheckpoint(model, binding); }

    /** @return a detached committed graph and position, excluding any outstanding proposal */
    public JournalCheckpoint<T> checkpoint() { return detached(model, sequence); }

    private JournalCheckpoint<T> detached(T state, long at) {
        return new JournalCheckpoint<>(binding.modelId(), binding.modelVersion(), root, history, at,
                JournalReplayer.copyCheckpoint(state, binding));
    }

    /**
     * Atomically catch up. An identical checkpoint preserves the retry window.
     * @param value snapshot and position from the same authoritative history
     * @return true if a newer checkpoint replaced the committed state
     * @throws JournalConflictException for an incompatible, older or divergent checkpoint
     * @throws IllegalStateException while an exchange or proposal is outstanding
     * @throws UncheckedIOException if saving client state fails
     */
    public boolean recover(JournalCheckpoint<T> value) {
        return install(value, false);
    }

    /**
     * Explicitly accept a newer checkpoint and archive an unresolved proposal atomically.
     * @param value authoritative checkpoint selected by the application
     * @throws IllegalStateException if busy or no durable proposal is pending
     * @throws JournalConflictException if the checkpoint is incompatible or not newer
     * @throws UncheckedIOException if saving the replacement and archive fails
     */
    public void resolvePending(JournalCheckpoint<T> value) {
        if (store == null) throw new IllegalStateException("Resolution requires a durable client");
        install(value, true);
    }

    private boolean install(JournalCheckpoint<T> value, boolean resolve) {
        begin(resolve);
        try {
            validate(binding, history, root, value);
            if (value.sequence() < sequence || value.state().getClass() != model.getClass()) {
                throw new JournalConflictException("Incompatible or older checkpoint");
            }
            if (value.sequence() == sequence) {
                if (resolve) throw new JournalConflictException("Resolution requires a newer checkpoint");
                if (!JournalReplayer.sameState(model, value.state(), binding)) {
                    throw new JournalConflictException("Divergent state at the same sequence");
                }
                return false;
            }
            T next = JournalReplayer.copyCheckpoint(value.state(), binding);
            save(next, value.sequence(), null, resolve);
            publish(next, value.sequence(), null, null);
            pending = null;
            return true;
        } finally { busy = false; }
    }

    /**
     * Stage a nonempty edit. Only a verified reply advances the committed position.
     * @param edit synchronous changes to a private copy
     * @return the proposal document, also available from {@link #pending()}
     * @throws IOException if encoding or verifying the proposal fails
     * @throws UncheckedIOException if saving the pending proposal fails
     */
    public String prepare(Consumer<? super T> edit) throws IOException {
        begin(false);
        try {
            Proposal<T> proposal = record(model, sequence, edit);
            if (proposal.sequence == sequence) throw new IllegalArgumentException("Empty proposal");
            save(model, sequence, proposal.document, false);
            pending = proposal;
            return proposal.document;
        } finally { busy = false; }
    }

    /**
     * @param request proposal document
     * @return a verified reply with no local edits
     * @throws IOException if the document codec fails
     */
    public String receive(String request) throws IOException {
        return receive(request, ignored -> { }, null);
    }

    /**
     * @param request proposal document
     * @param respond synchronous edits after replaying the proposal
     * @return the verified reply document
     * @throws IOException if the document codec fails
     */
    public String receive(String request, Consumer<? super T> respond) throws IOException {
        return receive(request, respond, null);
    }

    /**
     * Replay a proposal, record a response and persist before publishing either edit.
     * An exact retry returns the cached reply without invoking either callback.
     * @param request proposal document
     * @param respond synchronous edits after replaying the proposal
     * @param persist synchronous storage callback, or null for in-memory exchange
     * @return the verified reply document
     * @throws IOException if the document codec or persistence callback fails
     */
    public String receive(String request, Consumer<? super T> respond, Persistence<T> persist) throws IOException {
        begin(false);
        try {
            if (store != null) throw new IllegalStateException("A durable client cannot receive proposals");
            if (request.equals(lastRequest)) return lastReply;
            Proposal<T> input = replay(model, sequence, request);
            if (input.sequence == sequence) throw new IllegalArgumentException("Empty proposal");
            Proposal<T> next = record(input.state, input.sequence, respond);
            if (persist != null) persist.save(detached(next.state, next.sequence), next.document);
            publish(next.state, next.sequence, request, next.document);
            return next.document;
        } finally { busy = false; }
    }

    /**
     * A failed confirmation leaves the original proposal available for retry.
     * @param reply the receiver's V1 document
     * @throws IOException if decoding fails
     * @throws UncheckedIOException if saving the confirmed checkpoint fails
     */
    public void confirm(String reply) throws IOException {
        begin(true);
        try {
            Proposal<T> next = replay(pending.state, pending.sequence, reply);
            save(next.state, next.sequence, null, false);
            publish(next.state, next.sequence, null, null);
            pending = null;
        } finally { busy = false; }
    }

    /**
     * Discard a proposal after a definite refusal.
     * @throws UncheckedIOException if clearing the pending proposal fails
     */
    public void reject() {
        begin(true);
        try {
            save(model, sequence, null, false);
            pending = null;
        } finally { busy = false; }
    }

    private void begin(boolean requirePending) {
        if (busy || pending != null && !requirePending) throw new IllegalStateException("Journal exchange in progress");
        if (requirePending && pending == null) throw new IllegalStateException("No outstanding proposal");
        busy = true;
    }

    private void publish(T next, long at, String request, String reply) {
        model = next;
        sequence = at;
        lastRequest = request;
        lastReply = reply;
    }

    private Proposal<T> record(T base, long at, Consumer<? super T> edit) throws IOException {
        T working = JournalReplayer.copyCheckpoint(base, binding);
        var journal = JournalRecorder.recordFrame(working, binding, history, at, edit);
        // Keep the replay of the actual document, isolated from the editor and its listeners.
        Proposal<T> result = replay(base, at, writer.write(journal));
        if (result.sequence != at + journal.transactions().size()
                || !JournalReplayer.sameState(working, result.state, binding)) {
            throw new IllegalStateException("Encoded journal differs from recorded edit");
        }
        return result;
    }

    private Proposal<T> replay(T base, long at, String document) throws IOException {
        ChangeJournal journal = reader.read(Objects.requireNonNull(document));
        if (journal.baseSequence() != at || !root.equals(journal.root()) || !history.equals(journal.checkpoint())
                || !binding.modelId().equals(journal.model()) || journal.modelVersion() != binding.modelVersion()) {
            throw new JournalConflictException("Journal does not match the current checkpoint");
        }
        long end = position(at + journal.transactions().size());
        try {
            return new Proposal<>(document, JournalReplayer.replay(base, binding, history, journal), end);
        } catch (JournalReplayer.PreconditionException conflict) {
            throw new JournalConflictException(conflict);
        }
    }

    private static final class Proposal<T> {
        final String document;
        final T state;
        final long sequence;

        Proposal(String document, T state, long sequence) {
            this.document = document;
            this.state = state;
            this.sequence = sequence;
        }
    }
}

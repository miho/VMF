namespace Mihosoft.Vmf.Runtime;

/// <summary>Defines what a live model listener observes.</summary>
public enum ModelChangeScope
{
    Local,
    Recursive,
}

/// <summary>Provides synchronous listeners and optional in-memory recording for a mutable model object.</summary>
public sealed partial class ModelChanges
{
    private static int hasStreams;
    private readonly ObserverGroup local;
    private readonly ObserverGroup recursive;
    private readonly ModelReflectionRegistry.ModelBinding? readOnlyBinding;
    private CaptureBuffer? legacy;
    private CaptureBuffer? active;
    private CaptureBuffer Legacy => legacy ??= new(this);
    private bool RecordingActive => active is not null;

    private CaptureBuffer Manual
    {
        get
        {
            AtomicEdits.RequireIdle();
            return active is not null && active != legacy
                ? throw new InvalidOperationException("A journal owns the recording boundary.") : Legacy;
        }
    }

    internal CaptureBuffer BeginJournal(bool exposeLegacyHistory)
    {
        if (RecordingActive || CaptureBeforeObservers is not null || (exposeLegacyHistory && IsModelVersioningEnabled))
            throw new InvalidOperationException("The model already has an active recording.");
        var session = exposeLegacyHistory ? Legacy : new CaptureBuffer(this);
        session.Start();
        return session;
    }

    private int scalarRecordingRelayDepth;
    private long recordingGeneration;
    private bool appendingHistory;

    private ModelChanges(object owner, bool followContainment = true, ModelReflectionRegistry.ModelBinding? readOnlyBinding = null)
    {
        this.readOnlyBinding = readOnlyBinding;
        local = new(this, owner, isRecursive: false);
        recursive = new(this, owner, isRecursive: followContainment, recordingScope: true);
    }

    [Obsolete("Use ChangeRecorder.Open or UndoHistory.Open.", DiagnosticId = "VMF0001")]
    public bool IsRecording => active is not null && active == legacy;
    [Obsolete("Use ChangeRecorder.Open or UndoHistory.Open.", DiagnosticId = "VMF0001")]
    public ModelHistory<ModelChange> History => Legacy.History;
    [Obsolete("Use ChangeRecorder.Open or UndoHistory.Open.", DiagnosticId = "VMF0001")]
    public ModelHistory<ModelTransaction> Transactions => Legacy.Transactions;
    internal Action<ModelChange>? CaptureBeforeObservers { get; set; }

    /// <summary>Returns the change stream associated with the given model object identity.</summary>
    public static ModelChanges For(object owner)
    {
        ArgumentNullException.ThrowIfNull(owner);
        var stream = GetObservationNode(owner).StreamOf(owner);
        Volatile.Write(ref hasStreams, 1);
        return stream;
    }

    public IDisposable AddListener(Action<ModelChange> listener, ModelChangeScope scope = ModelChangeScope.Recursive)
    {
        if (!Enum.IsDefined(scope)) throw new ArgumentOutOfRangeException(nameof(scope));
        return (scope == ModelChangeScope.Recursive ? recursive : local).AddListener(listener);
    }

    public IDisposable AddLocalListener(Action<ModelChange> listener) => AddListener(listener, ModelChangeScope.Local);
    public IDisposable AddRecursiveListener(Action<ModelChange> listener) => AddListener(listener, ModelChangeScope.Recursive);

    public IDisposable AddPropertyListener(string propertyName, Action<ModelChange> listener,
        ModelChangeScope scope = ModelChangeScope.Local)
    {
        ArgumentNullException.ThrowIfNull(propertyName);
        ArgumentNullException.ThrowIfNull(listener);
        return AddListener(new NamedListener(propertyName, listener).Notify, scope);
    }

    // Keep the normal ordered callback, including when a nearer listener changes later subscriptions.
    // Only this built-in filter is eligible for the scalar fast path.
    private sealed class NamedListener(string name, Action<ModelChange> listener)
    {
        internal string Name { get; } = name;
        internal void Notify(ModelChange change)
        {
            if (change.PropertyName == Name) listener(change);
        }
    }

    public IDisposable AddFilteredListener(Predicate<ModelChange> filter, Action<ModelChange> listener,
        ModelChangeScope scope = ModelChangeScope.Local)
    {
        ArgumentNullException.ThrowIfNull(filter);
        ArgumentNullException.ThrowIfNull(listener);
        return AddListener(change =>
        {
            if (filter(change)) listener(change);
        }, scope);
    }

    [Obsolete("Use ChangeRecorder.Open or UndoHistory.Open.", DiagnosticId = "VMF0001")]
    public void Start() => Manual.Start();
    [Obsolete("Use ChangeRecorder.Open or UndoHistory.Open.", DiagnosticId = "VMF0001")]
    public void StartTransaction() => Manual.StartTransaction();
    [Obsolete("Use ChangeRecorder.Open or UndoHistory.Open.", DiagnosticId = "VMF0001")]
    public ModelTransaction? PublishTransaction() => Manual.PublishTransaction();
    [Obsolete("Use ChangeRecorder.Open or UndoHistory.Open.", DiagnosticId = "VMF0001")]
    public void Stop() => Manual.Stop();
    [Obsolete("Use ChangeRecorder.Open or UndoHistory.Open.", DiagnosticId = "VMF0001")]
    public void Clear() => Manual.Clear();

    /// <summary>Ordered post-delivery publication, privately owned unless using legacy recording.</summary>
    internal sealed class CaptureBuffer(ModelChanges stream)
    {
        internal readonly Queue<PendingChange> Pending = new();
        private int start;
        internal ModelHistory<ModelChange> History { get; } = new();
        internal ModelHistory<ModelTransaction> Transactions { get; } = new();
        internal bool IsRecording => stream.active == this;

        internal void Start()
        {
            Clear();
            stream.active = this;
            stream.recursive.Refresh();
            if (stream.legacy == this) stream.EnableModelVersioning();
        }

        internal void StartTransaction()
        {
            if (!IsRecording) throw new InvalidOperationException("Start recording before starting a transaction.");
            start = History.Count;
        }

        internal ModelTransaction? PublishTransaction()
        {
            int end = History.Count;
            if (start >= end) return null;
            var transaction = new ModelTransaction(History.Skip(start).Take(end - start));
            start = end;
            ModelObserverFailures.Rethrow(Transactions.Append(transaction)?.Notify(null));
            return transaction;
        }

        internal void Stop()
        {
            if (!IsRecording) return;
            try
            {
                PublishTransaction();
            }
            finally
            {
                start = History.Count;
                stream.active = null;
                stream.recordingGeneration++;
                Pending.Clear();
                if (stream.legacy == this) stream.DisableModelVersioning();
                stream.recursive.Refresh();
            }
        }

        internal void Clear()
        {
            stream.recordingGeneration++;
            Pending.Clear();
            start = 0;
            ModelObserverFailures.Rethrow(History.RemoveAll()?.Notify(null));
            ModelObserverFailures.Rethrow(Transactions.RemoveAll()?.Notify(null));
        }

        internal ModelHistory<ModelChange>.Notification? Insert(PendingChange entry)
        {
            int at = History.Count;
            while (at > start && History[at - 1].EnsureDeliveryStamp() > entry.Stamp) at--;
            return History.Insert(at, entry.Change);
        }
    }

    /// <summary>Returns additional observer errors collected during synchronous notification.</summary>
    public static IReadOnlyList<Exception> GetSuppressedObserverExceptions(Exception error)
    {
        ArgumentNullException.ThrowIfNull(error);
        return ModelObserverFailures.GetSuppressed(error);
    }

    /// <summary>Applies a generated scalar or reference setter and publishes the change to the live model.</summary>
    public static bool SetProperty<TOwner, TValue>(TOwner owner, ContainmentLink link, string modelName,
        ref TValue field, TValue value, Func<TOwner, TValue> get, Action<TOwner, TValue> set, bool isModelReference)
        where TOwner : class => SetProperty(owner, link, modelName, ref field, value, get, set, isModelReference, false);

    /// <summary>Generated binary snapshot models can preserve the sign of IEEE zero on assignment.</summary>
    public static bool SetProperty<TOwner, TValue>(TOwner owner, ContainmentLink link, string modelName,
        ref TValue field, TValue value, Func<TOwner, TValue> get, Action<TOwner, TValue> set,
        bool isModelReference, bool preserveSignedZero)
        where TOwner : class => SetProperty(owner, link, modelName, ref field, value, get, set, null,
            isModelReference, preserveSignedZero);

    /// <summary>Generated setters supply a direct field store for silent restoration.</summary>
    public static bool SetProperty<TOwner, TValue>(TOwner owner, ContainmentLink link, string modelName,
        ref TValue field, TValue value, Func<TOwner, TValue> get, Action<TOwner, TValue> set,
        Action<TOwner, TValue>? restore, bool isModelReference, bool preserveSignedZero = false)
        where TOwner : class
    {
        TValue oldValue = field;
        link.RequireKeyChange(owner, modelName, value);
        if (preserveSignedZero ? ModelPropertyValues<TValue>.AreEqual(oldValue, value, isModelReference)
            : ModelPropertyValues<TValue>.AreEqualForAssignment(oldValue, value, isModelReference)) return false;
        if (Volatile.Read(ref hasStreams) != 0 && link.ObservationOf(owner)?.Stream?.Rule(modelName) is { } rule)
            return MaintainProperty(rule, owner, link, modelName, ref field, oldValue, value, get, set, restore, isModelReference);
        if (AtomicEdits.Active)
        {
            DeferProperty(owner, link, modelName, oldValue, value, get, set, restore, isModelReference);
            field = value;
            return true;
        }
        field = value;
        return PublishProperty(owner, link, modelName, oldValue, value, get, set, isModelReference);
    }

    // Keep the closures out of the ordinary setter.
    private static bool MaintainProperty<TOwner, TValue>(MaintenanceRule rule, TOwner owner, ContainmentLink link,
        string modelName, ref TValue field, TValue oldValue, TValue value, Func<TOwner, TValue> get, Action<TOwner, TValue> set,
        Action<TOwner, TValue>? restore, bool isModelReference) where TOwner : class
    {
        if (AtomicEdits.Active)
        {
            AtomicEdits.CheckWrite(owner);
            if (restore == null) throw new NotSupportedException("Regenerate the model for atomic edits.");
            AtomicEdits.Store(() => restore(owner, oldValue), () => restore(owner, value));
        }
        field = value;
        AtomicEdits.Maintain(rule, new ModelPropertyChange<TOwner, TValue>(owner, modelName, oldValue, value,
            get, set, isModelReference), () => PublishProperty(owner, link, modelName, oldValue, value, get, set, isModelReference));
        return true;
    }

    private static void DeferProperty<TOwner, TValue>(TOwner owner, ContainmentLink link, string modelName,
        TValue oldValue, TValue value, Func<TOwner, TValue> get, Action<TOwner, TValue> set,
        Action<TOwner, TValue>? restore, bool isModelReference) where TOwner : class
    {
        if (restore == null) throw new NotSupportedException("Regenerate the model for atomic edits.");
        AtomicEdits.CheckWrite(owner);
        AtomicEdits.Store(() => restore(owner, oldValue), () => restore(owner, value));
        AtomicEdits.Signal(() => PublishProperty(owner, link, modelName, oldValue, value, get, set, isModelReference));
    }

    private static bool PublishProperty<TOwner, TValue>(TOwner owner, ContainmentLink link, string modelName,
        TValue oldValue, TValue value, Func<TOwner, TValue> get, Action<TOwner, TValue> set,
        bool isModelReference) where TOwner : class
    {
        // The link keeps the observation state of its object: an unobserved setter looks nothing up.
        if (Volatile.Read(ref hasStreams) == 0 || link.ObservationOf(owner) is not { } node) return true;
        var groups = node.Groups;
        var direct = SnapshotDirectPropertyObservers(node, modelName);
        if (groups.Length == 0 && !direct.HasObservers
            || ModelPropertyValues<TValue>.AreEqual(oldValue, value, isModelReference)) return true;

        // A direct listener (including INotifyPropertyChanged) can install modeled observers.
        // Only skip construction if there is no delivery at all, across every captured scope.
        if (!isModelReference && !direct.HasObservers && !NeedsScalarChange(groups, modelName)) return true;

        var change = new ModelPropertyChange<TOwner, TValue>(owner, modelName, oldValue, value, get, set, isModelReference);
        var recorders = SnapshotRecorders(groups);
        if (direct.HasObservers) DeliverDirectProperty(groups, recorders, direct, change, null);
        else Deliver(groups, recorders, change, null);
        return true;
    }

    private static bool NeedsScalarChange(ObservationRegistration[] groups, string name)
    {
        foreach (var registration in groups)
            if (registration.Group.NeedsScalarChange(name)) return true;
        return false;
    }

    internal static Action<ModelChange>? CaptureDelivery(object owner, IContainment? relationship = null) =>
        Volatile.Read(ref hasStreams) == 0 ? null : CaptureDelivery(FindObservationNode(owner), relationship);

    /// <param name="link">The containment link of the owner, which keeps its observation state.</param>
    internal static Action<ModelChange>? CaptureDelivery(object owner, ContainmentLink link, IContainment? relationship) =>
        Volatile.Read(ref hasStreams) == 0 ? null : CaptureDelivery(link.ObservationOf(owner), relationship);

    private static Action<ModelChange>? CaptureDelivery(ObservationNode? node, IContainment? relationship) =>
        node is { Groups: { Length: > 0 } groups } ? DeliveryTo(groups, relationship) : null;

    // A method of its own: an edit that nobody observes creates no closure.
    private static Action<ModelChange> DeliveryTo(ObservationRegistration[] groups, IContainment? relationship)
    {
        var recorders = SnapshotRecorders(groups);
        return change => Deliver(groups, recorders, change, relationship);
    }

    private static List<Recording>? SnapshotRecorders(ObservationRegistration[] groups)
    {
        List<Recording>? route = null;
        foreach (var registration in groups)
        {
            var stream = registration.Group.Stream;
            if (!stream.RecordingActive || Records(route, stream)) continue;
            (route ??= new()).Add(new(stream, stream.recordingGeneration));
        }
        return route;
    }

    private static bool Records(List<Recording>? route, ModelChanges stream)
    {
        if (route is null) return false;
        foreach (var recording in route)
        {
            if (ReferenceEquals(recording.Stream, stream)) return true;
        }
        return false;
    }

    private static void PrepareJournalEdit(List<Recording>? recorders, ModelChange change)
    {
        if (recorders is null || change.IsInverse) return;
        bool reference = change is { Kind: ModelChangeKind.Property, IsModelReference: true }
            and not ReciprocalReferenceChange;
        // Scalar, map and set commits can precede a nested scalar's recording relay.
        if (!change.RecordBeforeObservers && !reference
            && change is not ModelCollectionChange { RequiresEarlyCollectionCapture: true }) return;
        foreach (var recorder in recorders)
        {
            if (recorder.CanRecord) recorder.Stream.CaptureBeforeObservers?.Invoke(change);
        }
    }

    // A local or direct callback may immediately mutate the new subtree.
    // Attach every recursive relay before the first callback, in either order.
    private static IContainment? PrepareAttachment(ObservationRegistration[] groups, ModelChange change,
        IContainment? relationship)
    {
        if (relationship is null || change is not ModelContainmentPropertyChange { NewValue: not null })
            return relationship;
        foreach (var registration in groups) registration.Group.ReconcileChange(change, relationship);
        return null;
    }

    private static void Deliver(ObservationRegistration[] groups, List<Recording>? recorders, ModelChange change,
        IContainment? relationship)
    {
        using var operation = UndoHistory.BeginOperation(delivery: true);
        PrepareJournalEdit(recorders, change);
        relationship = PrepareAttachment(groups, change, relationship);
        if ((recorders is not null || groups.Length > 1) && change is
            ({ Kind: ModelChangeKind.Property, IsInverse: false } and not ReciprocalReferenceChange
            or { Kind: ModelChangeKind.List or ModelChangeKind.Map or ModelChangeKind.Set,
                IsModelReference: false, IsInverse: false }))
        {
            DeliverAtRecordingRelay(groups, recorders, change, relationship);
            return;
        }

        // Preserve the native recording phases for collection and relationship edits.
        if (recorders is not null && change.RecordBeforeObservers && !change.IsInverse)
        {
            foreach (var recorder in recorders)
            {
                if (recorder.CanRecord) recorder.Pending = recorder.Stream.Enqueue(change, change);
            }
        }

        Exception? failure = null;
        HashSet<ModelChanges>? merged = null;
        foreach (var registration in groups)
        {
            failure = registration.Group.Notify(change, relationship, failure,
                DeliveryFor(groups, registration.Group, change, ref merged));
        }
        if (recorders is not null)
        {
            foreach (var recorder in recorders)
            {
                // List and reference edits record after delivering their live notification.
                if (!change.RecordBeforeObservers && !change.IsInverse && recorder.CanRecord)
                {
                    var recorded = Primary(change, recorder.Stream, recorder.RecordingGeneration);
                    if (recorded is not null) recorder.Pending = recorder.Stream.Enqueue(recorded, change);
                }
                if (recorder.Pending is not null) recorder.Pending.IsReady = true;
            }
            foreach (var recorder in recorders) failure = recorder.Stream.AppendReadyHistory(failure);
        }
        ModelObserverFailures.Rethrow(failure);
    }

    private static void DeliverAtRecordingRelay(ObservationRegistration[] groups, List<Recording>? recorders,
        ModelChange change, IContainment? relationship)
    {
        // Two scopes at the source share one recording relay and one ordered listener snapshot.
        // Without a containment change there is no second group to reconcile.
        if (relationship is null && groups.Length == 2 && ReferenceEquals(groups[0].Group.Owner, change.Source)
            && ReferenceEquals(groups[0].Group.Peer, groups[1].Group))
        {
            var first = groups[0].Group;
            ModelObserverFailures.Rethrow(NotifyRecordingRelay(first.Stream.recursive, recorders, change, null, null, null,
                delivery: first.MergeListeners(first.Peer)));
            return;
        }

        HashSet<ModelChanges>? delivered = groups.Length > 1 ? new(ReferenceEqualityComparer.Instance) : null;
        HashSet<ModelChanges>? merged = null;
        Exception? failure = null;
        foreach (var registration in groups)
        {
            failure = NotifyRecordingRelay(registration.Group, recorders, change, relationship, delivered, failure,
                delivery: DeliveryFor(groups, registration.Group, change, ref merged));
        }
        ModelObserverFailures.Rethrow(failure);
    }

    private static Exception? NotifyRecordingRelay(ObserverGroup group, List<Recording>? recorders,
        ModelChange change, IContainment? relationship, HashSet<ModelChanges>? delivered, Exception? failure,
        bool reconcileAfterRecording = false, ModelListeners<ModelChange>.Subscription[]? delivery = null)
    {
        var stream = group.Stream;
        // Native recording uses the state at the relay. A portable checkpoint only covers later commits.
        bool record = !change.IsInverse && delivered?.Add(stream) != false && stream.RecordingActive
            && (stream.CaptureBeforeObservers is null || RecordingOwnsCommit(stream, recorders));
        long generation = stream.recordingGeneration;
        PendingChange? pending = null;
        if (record && change.RecordBeforeObservers)
        {
            pending = stream.Enqueue(change, change);
            stream.scalarRecordingRelayDepth++;
        }

        try
        {
            try
            {
                failure = reconcileAfterRecording ? group.NotifyListeners(change, failure, delivery)
                    : group.Notify(change, relationship, failure, delivery);
            }
            finally
            {
                if (pending is not null) stream.scalarRecordingRelayDepth--;
            }
            if (pending is null && record && stream.RecordingActive && generation == stream.recordingGeneration)
            {
                // Ordinary references and positional scalar edits record after this relay's callbacks.
                var recorded = Primary(change, stream, generation);
                if (recorded is not null) pending = stream.Enqueue(recorded, change);
            }
            if (pending is not null)
            {
                pending.IsReady = true;
                failure = stream.AppendReadyHistory(failure);
            }
            return failure;
        }
        finally
        {
            if (reconcileAfterRecording) group.ReconcileChange(change, relationship);
        }
    }

    private static bool RecordingOwnsCommit(ModelChanges stream, List<Recording>? recorders) =>
        recorders?.Exists(recorder => ReferenceEquals(recorder.Stream, stream) && recorder.CanRecord) == true;

    /// <summary>Queues a change for history; it is ordered by the stamp of the delivered change it records.</summary>
    private PendingChange Enqueue(ModelChange change, ModelChange delivered)
    {
        var entry = new PendingChange(change, delivered.EnsureDeliveryStamp());
        active!.Pending.Enqueue(entry);
        return entry;
    }

    /// <summary>
    /// The listeners a group calls for a change (portable contract E7). When both groups of a stream observe the
    /// changed object itself, the first of them calls the listeners of both, in the order they were added, and
    /// the other one calls none. Null: the group calls its own listeners. <paramref name="merged"/> records the
    /// streams of one change that already delivered; it is created when a stream first merges.
    /// </summary>
    private static ModelListeners<ModelChange>.Subscription[]? DeliveryFor(ObservationRegistration[] groups,
        ObserverGroup group, ModelChange change, ref HashSet<ModelChanges>? merged)
    {
        if (!ReferenceEquals(group.Owner, change.Source)) return null;
        var peer = group.Peer;
        bool peerObserves = false;
        foreach (var registration in groups)
        {
            if (!ReferenceEquals(registration.Group, peer)) continue;
            peerObserves = true;
            break;
        }
        if (!peerObserves) return null;
        merged ??= new(ReferenceEqualityComparer.Instance);
        if (!merged.Add(group.Stream)) return [];
        return group.MergeListeners(peer);
    }

    private Exception? AppendReadyHistory(Exception? failure)
    {
        // A relay can clear its old queue and start a fresh generation from a callback.
        // New changes still wait for that notification to complete.
        if (scalarRecordingRelayDepth != 0 || appendingHistory
            || active is null || !active.Pending.TryPeek(out var first) || !first.IsReady) return failure;
        appendingHistory = true;
        try
        {
            while (active is not null && active.Pending.TryPeek(out var entry) && entry.IsReady)
            {
                active.Pending.Dequeue();
                var notification = active.Insert(entry);
                if (notification is not null) failure = notification.Notify(failure);
            }
            return failure;
        }
        finally
        {
            appendingHistory = false;
        }
    }

    internal sealed class PendingChange(ModelChange change, long stamp)
    {
        internal ModelChange Change { get; } = change;
        internal long Stamp { get; } = stamp;
        internal bool IsReady { get; set; }
    }

    private sealed record Recording(ModelChanges Stream, long RecordingGeneration)
    {
        internal PendingChange? Pending { get; set; }
        internal bool CanRecord => Stream.RecordingActive && RecordingGeneration == Stream.recordingGeneration;
    }
}

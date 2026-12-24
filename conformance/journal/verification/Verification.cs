using System.Reflection;
using Mihosoft.Vmf.Runtime;
using Probe.Plant;

static Panel PanelOfGauges()
{
    var model = new Panel { Id = "panel" };
    for (int i = 0; i < 8; i++) model.Gauges.Add(new Gauge { Id = "g" + i });
    return model;
}

bool collision = false;
var full = new JournalBinding("Panel", 1, source => source is Gauge g
    ? collision && g.Id == "g7" ? "g6" : g.Id!
    : ((Panel)source).Id!);
var binding = args[0] == "auto" ? ModelSnapshot.CreateJournalBinding("Panel") : full;
ObserverFailure();

static void ObserverFailure()
{
    var model = PanelOfGauges();
    var a = model.Gauges[0]!;
    var b = model.Gauges[1]!;
    int seen = 0;
    var error = new ArgumentException("observer");
    using var history = UndoHistory.Open(model);
    using var stop = model.VmfChanges.AddListener(_ =>
    {
        if (b.LevelMm != 2) throw new Exception("half-committed");
        if (++seen == 1) throw error;
    });
    try
    {
        model.AtomicEdit(() => { a.LevelMm = 1; b.LevelMm = 2; });
        throw new Exception("missing observer error");
    }
    catch (ArgumentException ex) when (ReferenceEquals(ex, error)) { }
    stop.Dispose();
    if (seen != 2 || a.LevelMm != 1 || b.LevelMm != 2) throw new Exception("commit");
    history.Undo();
    if (a.LevelMm != 0 || b.LevelMm != 0) throw new Exception("undo after observer failure");
}

Atomic(binding);
Structural(binding);

static void Structural(JournalBinding binding)
{
    var model = PanelOfGauges();
    var items = model.Gauges;
    var first = items[0]!;
    var child = new Gauge { Id = "added" };
    using var rule = model.VmfChanges.Maintain("gauges", _ =>
    {
        if (ReferenceEquals(items[1], child)) child.LevelMm = 7;
    });
    using var history = UndoHistory.Open(model);
    using var recorder = JournalRecorder<Panel>.Open(model, ModelSnapshot.Registry, binding, "base");
    int seen = 0;
    using var raw = items.AddListener(_ => seen++);
    void Move()
    {
        items.RemoveAt(0);
        items.Insert(1, child);
        if (child.LevelMm != 7) throw new Exception("late maintenance");
        if (seen != 0) throw new Exception("early listener");
    }
    var stop = new InvalidOperationException("cancel");
    try { model.AtomicEdit(() => { Move(); throw stop; }); }
    catch (InvalidOperationException ex) when (ex == stop) { }
    if (!ReferenceEquals(items[0], first) || child.LevelMm != 0 || seen != 0 || history.CanUndo
        || recorder.PublishFrame() != null) throw new Exception("rollback");
    model.AtomicEdit(Move);
    if (seen != 2 || recorder.PublishFrame()?.Operations.Count != 3) throw new Exception("missing structure");
    if (history.Undo() != UndoResult.Applied || history.CanUndo || !ReferenceEquals(items[0], first)
        || child.LevelMm != 0 || recorder.PublishFrame() is null) throw new Exception("structural undo");
    if (history.Redo() != UndoResult.Applied || !ReferenceEquals(items[1], child)) throw new Exception("structural redo");
    var replay = JournalReplayer.Replay(PanelOfGauges(), binding, "base", recorder.Finish(), ModelSnapshot.Registry);
    if (replay.Gauges[1]!.LevelMm != 7) throw new Exception("structural replay");
}

static void Atomic(JournalBinding binding)
{
    var model = PanelOfGauges();
    var list = model.Gauges;
    var a = list[0]!;
    var b = list[1]!;
    using var history = UndoHistory.Open(model);
    a.LevelMm = 9;
    history.Undo();
    int seen = 0, batches = 0, direct = 0;
    ((System.ComponentModel.INotifyPropertyChanged)a).PropertyChanged += (_, _) => direct++;
    using var live = model.VmfChanges.AddListener(_ => seen++);
    using var done = model.VmfChanges.AfterEdit(_ => batches++);
    using var log = ChangeRecorder.Open(model);
    using var journal = JournalRecorder<Panel>.Open(model, ModelSnapshot.Registry, binding, "base");
    var error = new ArgumentException("cancel");
    try
    {
        model.AtomicEdit(() =>
        {
            a.LevelMm = 1;
            model.VmfChanges.AtomicEdit(() => { a.LevelMm = 2; b.LevelMm = 3; });
            if (seen != 0 || direct != 0 || a.LevelMm != 2) throw new Exception("tentative values");
            throw error;
        });
        throw new Exception("missing failure");
    }
    catch (ArgumentException ex) when (ReferenceEquals(ex, error)) { }
    foreach (var invalid in new Action[] { history.Clear, () => journal.PublishFrame() })
    {
        try
        {
            model.AtomicEdit(() => { a.LevelMm = 5; invalid(); });
            throw new Exception("missing guard");
        }
        catch (InvalidOperationException) { }
    }
    if (list.Count != 8 || !ReferenceEquals(a, list[0]) || a.LevelMm != 0 || b.LevelMm != 0 || seen != 0
        || direct != 0 || batches != 0 || !history.CanRedo || history.CanUndo || log.Changes.Count != 0
        || journal.PublishFrame() != null) throw new Exception("rollback leaked");
    model.AtomicEdit(() =>
    {
        a.LevelMm = 4;
        model.Edit(() => b.LevelMm = 5);
        a.LevelMm = 6;
    });
    if (seen != 3 || direct != 2 || batches != 1 || history.CanRedo || log.Changes.Count != 3
        || journal.PublishFrame()?.Operations.Count != 3) throw new Exception("committed edit");
    history.Undo();
    if (a.LevelMm != 0 || b.LevelMm != 0 || history.CanUndo) throw new Exception("undo");
    history.Redo();
    var replay = JournalReplayer.Replay(PanelOfGauges(), binding, "base", journal.Finish(), ModelSnapshot.Registry);
    if (replay.Gauges[0]!.LevelMm != 6 || b.LevelMm != 5) throw new Exception("redo replay");
}

foreach (var fault in new[] { "write", "idle", "finish", "id", "detached", "provider", "copy", "new" })
{
    var model = PanelOfGauges();
    var items = model.Gauges;
    using var check = JournalRecorder<Panel>.Open(model, ModelSnapshot.Registry, fault == "provider" ? full : binding, "base");
    items[0]!.LevelMm = 1;
    Publish(check);
    if (fault == "provider") collision = true;
    else if (fault == "detached")
    {
        var child = items[7]!;
        items.RemoveAt(7);
        Publish(check);
        child.LevelMm = 2;
        items.Add(child);
    }
    else
    {
        var target = items[7]!;
        if (fault == "copy")
        {
            var copy = typeof(JournalRecorder<Panel>).GetField("shadow", BindingFlags.NonPublic | BindingFlags.Instance)!;
            target = ((Panel)copy.GetValue(check)!).Gauges[7]!;
        }
        else if (fault == "new")
        {
            target = new Gauge { Id = "g8" };
            items.Add(target);
            Publish(check);
        }
        var field = typeof(Gauge).GetField("__vmfValue" + (fault == "id" ? "Id" : "LevelMm"),
            BindingFlags.NonPublic | BindingFlags.Instance)!;
        field.SetValue(target, fault == "id" ? "g6" : -0.0);
    }
    if (fault != "idle") items[0]!.LevelMm = 3;
    try
    {
        if (fault == "finish") check.Finish();
        else check.PublishFrame();
        throw new Exception("Accepted " + fault);
    }
    catch (InvalidOperationException) { }
    finally { collision = false; }
}

var root = PanelOfGauges();
var gauges = root.Gauges;
using var observer = gauges[0]!.VmfChanges.AddListener(_ => {
    if (gauges[0]!.LevelMm == -1) gauges[1]!.LevelMm = 0.25;
});
using var recorder = JournalRecorder<Panel>.Open(root, ModelSnapshot.Registry, binding, "base");
using var history = UndoHistory.Open(root);
gauges[0]!.LevelMm = -1;
Publish(recorder);
for (int i = 1; i <= args[1].Length; i++)
{
    var gauge = gauges[args[1][i - 1] - '0']!;
    double value = i + 0.125;
    void Edit() { gauge.LevelMm = -value; gauge.LevelMm = value; }
    if (i % 2 == 0) root.AtomicEdit(Edit);
    else root.Edit(Edit);
    Publish(recorder);
    if (recorder.PublishFrame() != null) throw new Exception("idle");
    if (i % 17 == 0)
    {
        history.Undo();
        Publish(recorder);
        history.Redo();
        Publish(recorder);
    }
    if (i % 31 == 0)
    {
        var child = gauges[7]!;
        gauges.RemoveAt(7);
        Publish(recorder);
        gauges.Add(child);
        Publish(recorder);
    }
}
var journal = recorder.Finish();
var replay = JournalReplayer.Replay(PanelOfGauges(), binding, "base", journal, ModelSnapshot.Registry);
if (ModelSnapshot.Write(root) != ModelSnapshot.Write(replay)) throw new Exception("replay");
Console.WriteLine(JournalJson.Write(journal));

static void Publish(JournalRecorder<Panel> recorder)
{
    if (recorder.PublishFrame() == null) throw new Exception("Missing frame");
}

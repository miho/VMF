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
    root.Edit(() => { gauge.LevelMm = -value; gauge.LevelMm = value; });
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

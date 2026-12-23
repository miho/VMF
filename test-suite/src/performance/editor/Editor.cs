using System.Diagnostics;
using Mihosoft.Vmf.Runtime;
using Probe.Plant;

foreach (string spec in args)
{
    var fields = spec.Split(':');
    int size = int.Parse(fields[1]), count = int.Parse(fields[2]);
    Run(fields[0], size, Math.Max(2, count / 4));
    Console.WriteLine(Run(fields[0], size, count));
}

static long Run(string operation, int size, int count)
{
    var root = new Panel { Id = "panel" };
    for (int i = 0; i < size; i++) root.Gauges.Add(new Gauge { Id = "g" + i });
    var x = root.Gauges[0]!;
    var y = root.Gauges[size - 1]!;
    bool single = operation == "write", cycle = operation == "undo-redo";
    void Move() => root.Edit(() => { x.LevelMm++; y.LevelMm++; });
    using var history = UndoHistory.Open(root, 100);
    using var journal = operation == "edit-journal" ? JournalRecorder<Panel>.Open(
        root, ModelSnapshot.Registry, ModelSnapshot.CreateJournalBinding("Panel"), "start") : null;
    if (cycle) Move();
    long start = Stopwatch.GetTimestamp();
    for (int i = 0; i < count; i++)
    {
        if (cycle)
        {
            if (history.Undo() != UndoResult.Applied || history.Redo() != UndoResult.Applied)
                throw new Exception("History refused a move");
        }
        else if (single) x.LevelMm++;
        else
        {
            Move();
            journal?.PublishFrame();
        }
    }
    long elapsed = Stopwatch.GetElapsedTime(start).Ticks * 100;
    if (journal != null && journal.Finish().Transactions.Count != count) throw new Exception("Lost a frame");
    int expected = cycle ? 1 : count;
    if (x.LevelMm != expected || y.LevelMm != (single ? 0 : expected)
        || history.Undo() != UndoResult.Applied || x.LevelMm != expected - 1
        || y.LevelMm != (single ? 0 : expected - 1)) throw new Exception("Wrong undo boundary");
    return elapsed;
}

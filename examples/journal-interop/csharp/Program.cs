using System.Globalization;
using Mihosoft.Vmf.Runtime;
using Probe.Plant;

var binding = ModelSnapshot.CreateJournalBinding("Panel");
if (args[1] == "wire")
{
#if VMF_WIRE_KEYS
    binding = binding.WithWirePropertyNames();
#else
    throw new NotSupportedException("Use a runtime with WithWirePropertyNames() for this mode.");
#endif
}

var checkpoint = new Panel { Id = "panel" };
checkpoint.Gauges.Add(new Gauge { Id = "gauge-0", LevelMm = 0.75 });
if (args[0] == "record")
{
    var journal = JournalRecorder<Panel>.RecordFrame(checkpoint, ModelSnapshot.Registry, binding, "base", 0L, panel =>
    {
        panel.Gauges.Add(new Gauge { Id = "gauge-1", LevelMm = double.Parse(args[3], CultureInfo.InvariantCulture) });
        panel.Gauges[0]!.LevelMm = double.Parse(args[2], CultureInfo.InvariantCulture);
    });
    Console.WriteLine(JournalJson.Write(journal));
    return;
}

var input = JournalJson.Read(Console.In.ReadToEnd());
bool conflict = args[0] == "conflict";
if (conflict) checkpoint.Gauges[0]!.LevelMm = 1.5;
var before = ModelSnapshot.Write(checkpoint);
try
{
    var result = JournalReplayer.Replay(checkpoint, binding, "base", input, ModelSnapshot.Registry);
    if (conflict || ReferenceEquals(checkpoint, result)) throw new InvalidOperationException("Expected independent replay.");
    Console.WriteLine(ModelSnapshot.Write(result));
}
catch (InvalidOperationException ex) when (conflict && ex.Message.Contains("Journal value disagrees"))
{
    Console.Error.WriteLine(ex.Message);
    Console.WriteLine(before);
}
finally
{
    if (ModelSnapshot.Write(checkpoint) != before)
        throw new InvalidOperationException("Replay modified the original checkpoint.");
}

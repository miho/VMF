using System.Runtime.CompilerServices;
using Eu.Mihosoft.Vmf.Portable.Documents;
using Mihosoft.Vmf.Runtime;
using Mihosoft.Vmf.Sync;
using Delegation = Eu.Mihosoft.Vmf.Portable.Delegation;
using Immutable = Eu.Mihosoft.Vmf.Portable.Immutable;
using Stable = Eu.Mihosoft.Vmf.Portable.Stableid;

if (RuntimeFeature.IsDynamicCodeSupported)
    throw new InvalidOperationException("Run the published NativeAOT executable.");

string directory = args[0];
if (args.Length == 2)
{
    ReadDocuments(args[1]);
    Console.WriteLine(".NET NativeAOT read Java JSON, Protobuf and journal.");
    return;
}

Directory.CreateDirectory(directory);
var tool = Tool.NewBuilder().WithName("gauge").WithSize(17).Build();
var catalog = Catalog.NewBuilder().WithTitle("Workshop").WithOptional(0).WithSerial(9007199254740993L)
    .WithMain(Section.NewBuilder().WithItems([tool]).Build()).WithFavorite(tool)
    .WithHighlights([tool, tool]).Build();
CheckCatalog(catalog);

var main = catalog.Main!;
try
{
    main.AtomicEdit(() => { tool.Size = 42; main.Items.Clear(); throw new InvalidOperationException("cancel"); });
    throw new Exception("Atomic body did not throw");
}
catch (InvalidOperationException failure) when (failure.Message == "cancel")
{
    Check(tool.Size == 17 && main.Items.Count == 1 && main.Items[0] == tool, "silent atomic rollback");
}
main.AtomicEdit(() => { main.Items.RemoveAt(0); main.Items.Add(tool); tool.Size = 18; });
Check(tool.Size == 18 && main.Items[0] == tool, "atomic commit");
tool.Size = 17;

Vmf.Portable.KeyedEdits.Check();

var roster = new Eu.Mihosoft.Vmf.Portable.Collections.Roster();
var member = new Eu.Mihosoft.Vmf.Portable.Collections.Member();
var team = new Eu.Mihosoft.Vmf.Portable.Collections.Team();
roster.Members.Add(member);
roster.Teams.Add(team);
void Enroll()
{
    roster.Ports.Put("http", null);
    roster.Tags.Add("ready");
    team.Members.Add(member);
}
try { roster.AtomicEdit(() => { Enroll(); throw new InvalidOperationException("cancel"); }); }
catch (InvalidOperationException failure) when (failure.Message == "cancel") { }
Check(roster.Ports.Count == 0 && roster.Tags.Count == 0 && member.Teams.Count == 0 && team.Members.Count == 0, "atomic membership rollback");
roster.AtomicEdit(Enroll);
Check(roster.Ports.ContainsKey("http") && roster.Tags.Contains("ready") && member.Teams[0] == team, "atomic membership commit");

var view = catalog.AsReadOnly();
var title = ModelSnapshot.Reflection.Reflect(catalog).FindProperty("title")!;
title.Set("Updated");
Check(view.Title == "Updated", "live read-only view");
title.Set("Workshop");
var type = ModelSnapshot.TypeCatalog.Find(typeof(Catalog))!;
Check(type.NewInstance() is Catalog && type.FindProperty("title") != null, "model type and factory");
var changes = ModelChanges.For(catalog);
var edit = ChangeRecorder.Capture(catalog, () => tool.Size = 23);
edit.Undo();
Check(tool.Size == 17, "nested undo");
edit.Redo();
Check(tool.Size == 23, "nested redo");
edit.Undo();
var history = UndoHistory.Open(catalog, 2);
changes.Edit(() => { tool.Size = 41; catalog.Title = "Published"; });
Check(history.Undo() == UndoResult.Applied && tool.Size == 17 && catalog.Title == "Workshop", "live undo");
Check(history.Redo() == UndoResult.Applied && tool.Size == 41 && catalog.Title == "Published", "live redo");
Check(history.Undo() == UndoResult.Applied, "restore baseline");
history.Dispose();
var copy = ModelSnapshot.Reflection.DeepCopy(catalog);
Check(!ReferenceEquals(copy.Favorite, tool), "independent graph");
CheckCatalog(copy);

var counter = new Delegation.Counter();
var operations = Delegation.ModelSnapshot.TypeCatalog.Find(typeof(Delegation.Counter))!;
Check(operations.FindMethod("add")!.Invoke(counter, 3) is 8, "reflective operation");
Check(operations.FindMethod("sum")!.Invoke(counter, 1, 2, 3) is 6, "params operation");
Check(operations.FindMethod("label", typeof(string))!.Invoke(counter, "test") is "test:hooked", "overload");
var red = new Immutable.ImmutableType("red");
var swatches = new Immutable.Swatches { Accent = new Immutable.Tint(red), Base = red };
var bytes = SnapshotProtobuf.Write(swatches, Immutable.ModelSnapshot.Registry);
var restored = SnapshotProtobuf.Read<Immutable.Swatches>(bytes, Immutable.ModelSnapshot.Registry);
Check(restored.Base?.Name == "red" && ReferenceEquals(restored.Accent!.Base, restored.Base), "shared immutable");
var board = Checkpoint();
Check(board.Validate().Count == 0, "valid board");
board.Priority = 101;
Check(board.Validate().Count > 0, "invalid board");

CheckCatalog(ModelSnapshot.ReadXml<Catalog>(ModelSnapshot.WriteXml(catalog)));
CheckCatalog(ModelSnapshot.ReadYaml<Catalog>(ModelSnapshot.WriteYaml(catalog)));
File.WriteAllText(Path.Combine(directory, "csharp.json"), ModelSnapshot.Write(catalog));
File.WriteAllBytes(Path.Combine(directory, "csharp.pb"), SnapshotProtobuf.Write(catalog, ModelSnapshot.Registry));
var journal = JournalRecorder<Stable.Board>.RecordFrame(Checkpoint(), Stable.ModelSnapshot.Registry,
    Binding(), "cp", 0, target =>
    {
        target.Title = "Updated";
        target.ActiveSlot!.Label = "B";
    });
File.WriteAllText(Path.Combine(directory, "csharp-journal.json"), JournalJson.Write(journal));
File.WriteAllBytes(Path.Combine(directory, "csharp-journal.pb"), JournalProtobuf.Write(journal));
ReadDocuments("csharp");
Console.WriteLine(".NET NativeAOT verified generated models, reflection, history, validation, snapshots and replay.");

void ReadDocuments(string writer)
{
    string path = Path.Combine(directory, writer);
    CheckCatalog(ModelSnapshot.Read<Catalog>(File.ReadAllText(path + ".json")));
    CheckCatalog(SnapshotProtobuf.Read<Catalog>(File.ReadAllBytes(path + ".pb"), ModelSnapshot.Registry));
    var initial = Checkpoint();
    var document = File.ReadAllText(path + "-journal.json");
    var binary = JournalProtobuf.Read(File.ReadAllBytes(path + "-journal.pb"));
    Check(JournalJson.Write(binary) == JournalJson.Write(JournalJson.Read(document)), "matching journal formats");
    var replayed = JournalReplayer.Replay(initial, Binding(), "cp", 0L, binary, Stable.ModelSnapshot.Registry);
    Check(initial.Title == "Initial" && initial.ActiveSlot!.Label == "A", "checkpoint unchanged");
    Check(replayed.Title == "Updated" && replayed.ActiveSlot!.Label == "B"
          && ReferenceEquals(replayed.Slots.Single(), replayed.ActiveSlot)
          && ReferenceEquals(replayed.ActiveSlot.Board, replayed), "journal replay");

    var registry = Stable.ModelSnapshot.Registry;
    var editor = new JournalSession<Stable.Board>(registry, Binding(), "cp", initial);
    JournalClientState<Stable.Board> disk = new(editor.Checkpoint(), null);
    JournalClientState<Stable.Board>? archive = null;
    bool Save(JournalClientState<Stable.Board> next, JournalClientState<Stable.Board>? unresolved)
    {
        disk = next;
        if (unresolved is not null) archive = unresolved;
        return true;
    }
    var peer = JournalSession<Stable.Board>.OpenClient(registry, Binding(), "cp", "b", disk, Save);
    editor.Receive(document);
    Check(peer.Recover(editor.Checkpoint()), "missed native checkpoint");
    peer.Prepare(board => board.ActiveSlot!.Label = "C");
    peer = JournalSession<Stable.Board>.ResumeClient(registry, Binding(), "cp", "b", disk, Save);
    peer.Confirm(editor.Receive(peer.Pending!));
    Check(disk.Pending is null && disk.Checkpoint.Sequence == 2 && !peer.Recover(editor.Checkpoint())
          && peer.Snapshot().ActiveSlot!.Label == "C", "native journal session");
    var pending = peer.Prepare(board => board.ActiveSlot!.Label = "D");
    editor.Receive(pending, board => board.ActiveSlot!.Label = "E");
    peer.ResolvePending(editor.Checkpoint());
    Check(archive?.Pending == pending && archive!.Checkpoint.Sequence == 2
          && archive.Checkpoint.State.ActiveSlot!.Label == "C" && disk.Pending is null
          && peer.Snapshot().ActiveSlot!.Label == "E", "native client archive");
    Console.WriteLine($".NET NativeAOT resumed a {writer} journal and archived an unresolved proposal.");
}

static void CheckCatalog(Catalog value)
{
    var item = value.Main!.Items.Single();
    Check(item is Tool { Size: 17, Name: "gauge" } && ReferenceEquals(value.Favorite, item)
          && value.Highlights.Count == 2 && value.Highlights.All(x => ReferenceEquals(x, item)), "reference identity");
    Check(value.Serial == 9007199254740993L && value.Optional == 0 && value.Title == "Workshop", "scalar values");
}

static Stable.Board Checkpoint()
{
    var board = new Stable.Board { Id = "b", Priority = 5, Title = "Initial", Tag = "AA-17" };
    var slot = new Stable.Slot { Code = "s", Label = "A" };
    board.Slots.Add(slot);
    board.ActiveSlot = slot;
    return board;
}

static JournalBinding Binding() => Stable.ModelSnapshot.CreateJournalBinding("aot.board", 1);

static void Check(bool success, string operation)
{
    if (!success) throw new InvalidOperationException("Failed " + operation);
}

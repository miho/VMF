using Eu.Mihosoft.Vmf.Portable.Tree;
using Eu.Mihosoft.Vmf.Portable.Documents;
using Queries = Eu.Mihosoft.Vmf.Portable.Delegation;
using Members = Eu.Mihosoft.Vmf.Portable.Collections;
using Links = Eu.Mihosoft.Vmf.Portable.References;
using Sheets = Eu.Mihosoft.Vmf.Portable.Validation;
using Mihosoft.Vmf.Runtime;

namespace Vmf.Portable;

internal static class AtomicChecks
{
    private static void Require(bool ok, [System.Runtime.CompilerServices.CallerLineNumber] int line = 0)
    {
        if (!ok) throw new Exception($"Atomic edit invariant at {line}");
    }

    private static void Membership()
    {
        var root = new Members.Roster();
        var ports = root.Ports;
        ports.PutAll([new("a", 1), new("b", null), new("c", 3)]);
        root.Tags.Add("before");
        root.Stages.AddRange(["a", "b"]);
        var first = new Members.Member();
        var second = new Members.Member();
        root.Members.AddRange([first, second]);
        root.Selected.Add(first);
        root.Queue.Add(first);
        var left = new Members.Bin();
        var right = new Members.Bin();
        var item = new Members.Part();
        root.Bins.AddRange([left, right]);
        left.Items.Add(item);
        List<string> events = [];
        List<bool> batches = [];
        using var map = ports.AddListener(_ => events.Add("ports"));
        using var viewMap = root.AsReadOnly().Ports.AddListener(_ => events.Add("view-ports"));
        using var tags = root.Tags.AddListener(_ => events.Add("tags"));
        using var viewTags = root.AsReadOnly().Tags.AddListener(_ => events.Add("view-tags"));
        using var stages = root.Stages.AddListener(_ => events.Add("stages"));
        using var recursive = root.VmfChanges.AddListener(_ => events.Add("root"));
        using var completed = root.VmfChanges.AfterEdit(b => batches.Add(b.Failure is not null));
        using var history = UndoHistory.Open(root);
        using var recorder = ChangeRecorder.Open(root);
        void Edit()
        {
            ports.Remove("b");
            ports.Put("d", 4);
            root.Tags.Add("after");
            root.Stages.Add("c");
            root.Selected.Add(second);
            root.Queue.Add(second);
            right.Items.Add(item);
            Require(item.Bin == right && root.Selected.Count == 2 && events.Count == 0);
        }
        var cancel = new InvalidOperationException("cancel");
        try
        {
            root.AtomicEdit(() =>
            {
                ports.Put("a", 17);
                root.Tags.Remove("before");
                Edit();
                ports.Clear();
                root.Tags.Clear();
                root.Queue.Clear();
                throw cancel;
            });
            throw new Exception("Missing failure");
        }
        catch (InvalidOperationException ex) when (ex == cancel) { }
        Require(ports == root.Ports && ports.Keys.SequenceEqual(["a", "b", "c"]) && ports["a"] == 1 && ports["b"] is null);
        Require(root.Tags.Single() == "before" && root.Stages.SequenceEqual(["a", "b"]) && item.Bin == left);
        Require(left.Items.Contains(item) && root.Queue.Single() == first && !root.Selected.Contains(second));
        Require(events.Count == 0 && batches.Count == 0 && recorder.Changes.Count == 0 && !history.CanUndo);
        root.AtomicEdit(Edit);
        Require(batches.SequenceEqual([false]) && new[] { "ports", "tags", "view-ports", "view-tags", "stages", "root" }.All(events.Contains));
        Require(history.Undo() == UndoResult.Applied && !history.CanUndo && item.Bin == left);
        Require(ports.ContainsKey("b") && !ports.ContainsKey("d") && !root.Tags.Contains("after") && root.Stages.Count == 2);
        Require(root.Queue.Single() == first && !root.Selected.Contains(second));
        Require(history.Redo() == UndoResult.Applied && item.Bin == right && root.Selected.Contains(second));
    }

    private static void Opposites()
    {
        var root = new Links.Directory();
        var a = new Links.Partner();
        var b = new Links.Partner();
        var c = new Links.Partner();
        var d = new Links.Partner();
        root.People.AddRange([a, b, c, d]);
        a.PartnerReference = b;
        c.PartnerReference = d;
        var source = new Links.EntityOneB();
        var other = new Links.EntityOneB();
        var old = new Links.EntityTwoB();
        var next = new Links.EntityTwoB();
        root.Sources.AddRange([source, other]);
        root.Targets.AddRange([old, next]);
        source.Ref = old;
        other.Ref = old;
        var left = new Links.EntityOneC();
        var right = new Links.EntityTwoC();
        root.Left.Add(left);
        root.Right.Add(right);
        var linked = new Links.Partner();
        var outsider = new Links.Partner();
        root.People.Add(linked);
        linked.PartnerReference = outsider;
        List<string> seen = [];
        List<bool> batches = [];
        using var events = root.VmfChanges.AddListener(e => seen.Add(e.PropertyName));
        using var completed = root.VmfChanges.AfterEdit(e => batches.Add(e.Failure is not null));
        var cancel = new InvalidOperationException("cancel");
        using var history = UndoHistory.Open(root);
        void Edit()
        {
            a.PartnerReference = c;
            Require(b.PartnerReference is null && d.PartnerReference is null && c.PartnerReference == a);
            b.PartnerReference = d;
            source.Ref = next;
            left.Refs.Add(right);
            Require(next.Refs.Single() == source && old.Refs.Single() == other && right.Refs.Single() == left);
            Require(seen.Count == 0);
        }
        void Restored()
        {
            Require(a.PartnerReference == b && b.PartnerReference == a && c.PartnerReference == d && d.PartnerReference == c);
            Require(source.Ref == old && old.Refs[0] == source && next.Refs.Count == 0);
            Require(left.Refs.Count == 0 && right.Refs.Count == 0);
        }
        try { root.AtomicEdit(() => { Edit(); throw cancel; }); }
        catch (InvalidOperationException ex) when (ex == cancel) { }
        Restored();
        Require(seen.Count == 0 && batches.Count == 0 && !history.CanUndo);
        try { root.AtomicEdit(() => a.PartnerReference = new Links.Partner()); throw new Exception("Cross-root link accepted"); }
        catch (ArgumentException) { Restored(); }
        try { root.AtomicEdit(() => a.PartnerReference = linked); throw new Exception("Displaced partner outside the root"); }
        catch (ArgumentException) { Restored(); }
        Require(linked.PartnerReference == outsider && outsider.PartnerReference == linked && seen.Count == 0 && batches.Count == 0);
        root.AtomicEdit(Edit);
        Require(batches.SequenceEqual([false]) && seen.Count != 0);
        Require(history.Undo() == UndoResult.Applied && !history.CanUndo);
        Restored();
        Require(history.Redo() == UndoResult.Applied && a.PartnerReference == c && b.PartnerReference == d && source.Ref == next && right.Refs.Single() == left);

        var release = ChangeRecorder.Capture(root, () => root.AtomicEdit(() => a.PartnerReference = null));
        Require(release.CanUndo);
        var newcomer = new Links.Partner { PartnerReference = c };
        Require(!release.CanUndo && c.PartnerReference == newcomer && a.PartnerReference is null);

        var roster = new Members.Roster();
        var member = new Members.Member();
        var team = new Members.Team();
        roster.Teams.Add(team);
        var secondTeam = new Members.Team();
        roster.Teams.Add(secondTeam);
        roster.Members.Add(member);
        using var h = UndoHistory.Open(roster);
        try { roster.AtomicEdit(() => team.Members.Add(new Members.Member())); throw new Exception("Cross-root set accepted"); }
        catch (ArgumentException) { Require(team.Members.Count == 0); }
        try
        {
            roster.AtomicEdit(() =>
            {
                team.Members.Add(member);
                Require(member.Teams.Single() == team);
                throw cancel;
            });
        }
        catch (InvalidOperationException ex) when (ex == cancel) { }
        Require(team.Members.Count == 0 && member.Teams.Count == 0 && !h.CanUndo);
        roster.AtomicEdit(() => member.Teams.Add(team));
        Require(team.Members.Contains(member));
        Require(h.Undo() == UndoResult.Applied && team.Members.Count == 0 && member.Teams.Count == 0);
        Require(h.Redo() == UndoResult.Applied && team.Members.Contains(member));
        roster.AtomicEdit(() =>
        {
            member.Teams.RemoveAt(0);
            secondTeam.Members.Add(member);
        });
        Require(h.Undo() == UndoResult.Applied && member.Teams.Single() == team);
        Require(h.Redo() == UndoResult.Applied && member.Teams.Single() == secondTeam);
    }

    private static void MembershipJournal()
    {
        static Members.Roster Checkpoint()
        {
            var root = new Members.Roster();
            root.Members.Add(new Members.Member());
            root.Teams.Add(new Members.Team());
            return root;
        }
        var root = Checkpoint();
        var binding = new JournalBinding("atomic.roster", 1, model => model switch
        {
            Members.Roster => "roster",
            Members.Member => "member",
            Members.Team => "team",
            _ => throw new ArgumentException()
        });
        var registry = Members.ModelSnapshot.Registry;
        using var journal = JournalRecorder<Members.Roster>.Open(root, registry, binding, "base");
        void Edit()
        {
            root.Ports.Put("http", null);
            root.Tags.Add("ready");
            root.Stages.Add("draft");
            root.Teams[0]!.Members.Add(root.Members[0]!);
        }
        var cancel = new InvalidOperationException("cancel");
        try { root.AtomicEdit(() => { Edit(); throw cancel; }); }
        catch (InvalidOperationException ex) when (ex == cancel) { }
        Require(journal.PublishFrame() is null);
        root.AtomicEdit(Edit);
        Require(journal.PublishFrame() is not null);
        var copy = JournalReplayer.Replay(Checkpoint(), binding, "base", journal.Finish(), registry);
        Require(copy.Ports.ContainsKey("http") && copy.Ports["http"] is null);
        Require(copy.Tags.Contains("ready") && copy.Stages.Single() == "draft");
        Require(copy.Members[0]!.Teams[0] == copy.Teams[0] && copy.Teams[0]!.Members.Contains(copy.Members[0]!));
    }

    private static void SynchronousCallbacks()
    {
        var node = new Node();
        using var history = UndoHistory.Open(node);
        bool entered = false;
        Action asyncAction = async () => { entered = true; await Task.CompletedTask; };
        Action mixed = () => node.Name = "Unexpected";
        mixed += asyncAction;
        foreach (Action<Action> run in new Action<Action>[] { node.Edit, node.AtomicEdit })
        {
            try
            {
                run(mixed);
                throw new Exception("Accepted an asynchronous edit");
            }
            catch (ArgumentException error) when (error.ParamName == "action") { }
            Require(!entered && node.Name != "Unexpected" && !node.VmfChanges.IsEditing && !history.CanUndo);
        }
    }

    private static void ListMinima()
    {
        var schema = Sheets.ModelSnapshot.GenerateJsonSchema<Sheets.Sheet>();
        var fields = System.Text.Json.Nodes.JsonNode.Parse(schema)!["properties"]!;
        Require(fields["columns"]!["minItems"]!.GetValue<int>() == 1);
        Require(fields["rows"]!["minItems"]!.GetValue<int>() == 2);

        var book = new Sheets.Workbook();
        var left = new Sheets.Sheet();
        var right = new Sheets.Sheet();
        book.Sheets.AddRange([left, right]);
        var columns = left.Columns;
        var rows = left.Rows;
        var a = new Sheets.Row { Label = "A" };
        var b = new Sheets.Row { Label = "B" };
        columns.Add("Title");
        rows.AddRange([a, b]);
        right.Columns.Add("Title");
        right.Rows.AddRange([new Sheets.Row(), new Sheets.Row()]);
        using var history = UndoHistory.Open(book);
        book.AtomicEdit(() =>
        {
            columns.Clear();
            rows.Clear();
            columns.Add("Name");
            rows.AddRange([b, a]);
            book.RequireValid();
        });
        Require(history.Undo() == UndoResult.Applied && !history.CanUndo);
        Require(columns.SequenceEqual(["Title"]) && rows.Count == 2 && rows[0] == a && rows[1] == b);

        List<string> events = [];
        using var live = book.VmfChanges.AddListener(c => events.Add(c.PropertyName));
        using var done = book.VmfChanges.AfterEdit(_ => events.Add("batch"));
        using (var recorder = ChangeRecorder.Open(book))
        {
            try
            {
                book.AtomicEdit(() =>
                {
                    columns.Clear();
                    a.Sheet = right;
                    book.RequireValid();
                });
                throw new Exception("Undersized lists accepted");
            }
            catch (ModelValidationException ex) { Require(ex.Report.Issues.Count == 2); }
            Require(events.Count == 0 && recorder.Changes.Count == 0 && !history.CanUndo && history.CanRedo);
            Require(columns.SequenceEqual(["Title"]) && rows.Count == 2 && rows[0] == a && rows[1] == b);
            Require(a.Sheet == left && b.Sheet == left && right.Rows.Count == 2);
        }
        Require(history.Redo() == UndoResult.Applied && !history.CanRedo);
        Require(columns.SequenceEqual(["Name"]) && rows.Count == 2 && rows[0] == b && rows[1] == a);
        Require(a.Sheet == left && b.Sheet == left);

        book.AtomicEdit(columns.Clear);
        Require(columns.Count == 0 && book.Validate().Count == 1);
    }

    private static void DelegatedQueries()
    {
        var panel = new Queries.Panel();
        var reading = new Queries.Reading();
        panel.Readings.Add(reading);
        var method = Queries.ModelSnapshot.TypeCatalog.TypeOf(reading)!.FindMethod("doubled")!;
        using var history = UndoHistory.Open(panel);
        int events = 0;
        using var listener = panel.VmfChanges.AddListener(_ => events++);
        foreach (int count in new[] { -1, -2, 3 })
        {
            try
            {
                panel.AtomicEdit(() =>
                {
                    reading.Count = count;
                    Require(reading.Doubled() == 6 && (int)method.Invoke(reading)! == 6);
                    throw new ArgumentException("abort");
                });
                throw new Exception("query did not abort");
            }
            catch (InvalidOperationException) when (count < 0) { }
            catch (ArgumentException) when (count == 3) { }
            Require(reading.Count == 0 && reading.Notes.Count == 0 && events == 0 && !history.CanUndo);
        }
        panel.AtomicEdit(() => reading.Count = 3);
        Require(events == 1 && reading.Doubled() == 6);
        Require(history.Undo() == UndoResult.Applied && reading.Doubled() == 0);
        Require(history.Redo() == UndoResult.Applied && reading.Doubled() == 6);
        try
        {
            reading.ReplaceBehavior(new Queries.Reading.DefaultReading());
            throw new Exception("query replaced");
        }
        catch (InvalidOperationException) { Require(reading.BehaviorOverride == null); }
        var other = new Queries.Counter();
        try
        {
            panel.AtomicEdit(() => other.ReplaceBehavior(new Hosts.CounterDefault()));
            throw new Exception("replacement inside atomic edit");
        }
        catch (InvalidOperationException) { Require(other.BehaviorOverride == null); }
        var square = new Queries.Square();
        square.AtomicEdit(() => { square.Name = "A"; Require(square.Describe() == "shape A"); });
        foreach (Action<Action> edit in new Action<Action>[] {
            body => new Queries.Gallery().AtomicEdit(body), body => new Queries.Tile().AtomicEdit(body),
            body => other.AtomicEdit(body) })
        {
            try { edit(() => throw new Exception("entered an ineligible body")); throw new Exception("accepted"); }
            catch (NotSupportedException) { }
        }
    }

    private static void ObserveNewChild()
    {
        foreach (bool first in new[] { true, false })
        {
            var old = new Box();
            var owner = new Box { Inner = old };
            var next = new Box { Name = "before" };
            IDisposable Listen() => owner.VmfChanges.AddLocalListener(e =>
            {
                if (!e.IsReplay && e.PropertyName == "inner" && ReferenceEquals(owner.Inner, next)) next.Name = "during";
            });
            using var early = first ? Listen() : null;
            using var h = UndoHistory.Open(owner);
            using var late = first ? null : Listen();
            owner.Edit(() => owner.Inner = next);
            Require(next.Name == "during");
            Require(h.Undo() == UndoResult.Applied && ReferenceEquals(owner.Inner, old));
            Require(next.Name == "before" && next.Outer == null);
            Require(h.Redo() == UndoResult.Applied && ReferenceEquals(owner.Inner, next));
            Require(next.Name == "during" && ReferenceEquals(next.Outer, owner));
        }
    }

    private static void MaintainedSlot(bool atomic)
    {
        var owner = new Box();
        var a = new Box();
        var b = new Box();
        var abort = new ArgumentException("cancel");
        List<object?> calls = [];
        int events = 0;
        using var watch = owner.VmfChanges.AddListener(e =>
        {
            if (e.IsReplay) return;
            Require(owner.Inner == null || owner.Inner.Name == "ready");
            events++;
        });
        try
        {
            owner.VmfChanges.Maintain("outer", _ => {});
            throw new Exception("Container accepted");
        }
        catch (ArgumentException) { }
        using var rule = owner.VmfChanges.Maintain("inner", e =>
        {
            var old = (Box?)e.OldValue;
            var next = (Box?)e.NewValue;
            Require(ReferenceEquals(e.Source, owner) && e.PropertyName == "inner" && ReferenceEquals(owner.Inner, next));
            Require(old?.Outer == null && (next == null || ReferenceEquals(next.Outer, owner)));
            calls.Add(old);
            calls.Add(next);
            owner.Name = next == null ? "empty" : "full";
            if (next != null) next.Name = "ready";
            if (ReferenceEquals(next, b) && old == null) throw abort;
        });
        using var h = UndoHistory.Open(owner);
        using var r = ChangeRecorder.Open(owner);
        if (atomic)
        {
            foreach (bool caught in new[] { true, false })
            {
                try
                {
                    owner.AtomicEdit(() =>
                    {
                        if (caught)
                        {
                            try { owner.Inner = b; }
                            catch (ArgumentException ex) { Require(ex == abort); }
                        }
                        else { owner.Inner = a; throw abort; }
                    });
                    throw new Exception("Missing rollback");
                }
                catch (ArgumentException ex) { Require(ex == abort); }
                Require(owner.Inner == null && owner.Name == null && a.Outer == null && b.Outer == null);
                Require(a.Name == null && b.Name == null && events == 0 && r.Changes.Count == 0 && !h.CanUndo);
                calls.Clear();
            }
        }
        b.Name = "ready";
        void Body()
        {
            owner.Inner = a;
            Require(owner.Name == "full" && a.Name == b.Name);
            owner.Inner = a;
            owner.Inner = b;
            owner.Inner = null;
            Require(owner.Name == "empty" && (events == 0) == atomic);
        }
        if (atomic) owner.AtomicEdit(Body);
        else owner.Edit(Body);
        Require(calls.SequenceEqual([null, a, a, b, b, null], ReferenceEqualityComparer.Instance));
        Require(events > 0 && r.Changes.Count == 3);
        Require(h.Undo() == UndoResult.Applied && !h.CanUndo && owner.Name == null && a.Name == null);
        Require(h.Redo() == UndoResult.Applied && owner.Name == "empty" && a.Name == "ready");
        Require(calls.Count == 6 && a.Outer == null && b.Outer == null);
        try { owner.Edit(() => owner.Inner = b); throw new Exception("Missing live rule failure"); }
        catch (ArgumentException ex) when (ex == abort) { }
        Require(ReferenceEquals(owner.Inner, b) && ReferenceEquals(b.Outer, owner) && owner.Name == "full");
        Require(h.Undo() == UndoResult.Applied && owner.Inner == null && owner.Name == "empty");
    }

    private static void SlotTransfer()
    {
        var child = new Section();
        var equal = new Section();
        var x = new Catalog { Main = child };
        var y = new Catalog { Main = equal };
        List<string> order = [];
        using var source = x.VmfChanges.Maintain("main", e =>
        {
            Require(x.Main == null && ReferenceEquals(y.Main, child));
            x.Title = "moved";
            order.Add("source");
        });
        using var destination = y.VmfChanges.Maintain("main", e =>
        {
            Require(x.Main == null && ReferenceEquals(e.OldValue, y.Main == null ? child : equal));
            order.Add(y.Main == null ? "remove" : "destination");
        });
        y.Edit(() => y.Main = child);
        y.AtomicEdit(() => y.Sections.Add(child));
        Require(y.Main == null && ReferenceEquals(y.Sections[0], child) && x.Title == "moved");
        Require(order.SequenceEqual(["source", "destination", "remove"]));

        var doc = new Catalog();
        var section = new Section();
        doc.Sections.Add(section);
        using var rule = doc.VmfChanges.Maintain("main", _ =>
        {
            Require(doc.Sections.Count == 0);
            section.Name = "front";
        });
        using var h = UndoHistory.Open(doc);
        using var r = ChangeRecorder.Open(doc);
        doc.AtomicEdit(() => doc.Main = section);
        Require(r.Changes.Count == 1 && section.Name == "front");
        Require(h.Undo() == UndoResult.Applied && doc.Main == null);
        Require(ReferenceEquals(doc.Sections[0], section) && section.Name == null);
        Require(h.Redo() == UndoResult.Applied && ReferenceEquals(doc.Main, section));
    }

    private static void Maintenance()
    {
        var doc = new Queries.Reading();
        doc.Notes.AddRange(["a", "b", "c", "d"]);
        doc.Spellings.AddRange(["A", "B", "C", "D"]);
        List<string> events = [], calls = [];
        int batches = 0;
        var abort = new ArgumentException("cancel");
        using var watch = doc.VmfChanges.AddListener(c =>
        {
            Require(doc.Notes.Count == doc.Spellings.Count && doc.Key == doc.Name?.Trim());
            events.Add(c.PropertyName);
        });
        using var completion = doc.VmfChanges.AfterEdit(_ => batches++);
        using var names = doc.VmfChanges.Maintain("name", _ =>
        {
            doc.Key = doc.Name!.Trim();
            if (doc.Key == "bad") throw abort;
        });
        using var notes = doc.VmfChanges.Maintain("notes", c =>
        {
            var removed = ((ModelCollectionChange)c).Removed.Single();
            calls.Add((string)removed.Value!);
            doc.Spellings.RemoveAt(removed.Index!.Value);
        });
        using var h = UndoHistory.Open(doc);
        using var r = ChangeRecorder.Open(doc);
        doc.Name = " First ";
        Require(doc.Key == "First" && events.SequenceEqual(["name", "key"]));
        Require(h.Undo() == UndoResult.Applied && !h.CanUndo && doc.Key == null);
        events.Clear(); batches = 0; r.Clear();
        foreach (bool fromRule in new[] { true, false })
        {
            try
            {
                doc.AtomicEdit(() =>
                {
                    doc.Notes.RemoveAt(1);
                    doc.Name = fromRule ? "bad" : " ok ";
                    if (!fromRule) throw abort;
                });
                throw new Exception("Missing rollback");
            }
            catch (ArgumentException error) when (error == abort) { }
            Require(events.Count == 0 && batches == 0 && r.Changes.Count == 0 && !h.CanUndo && h.CanRedo);
            Require(doc.Name == null && doc.Key == null && doc.Notes.Count == 4 && doc.Spellings.Count == 4);
        }
        calls.Clear();
        doc.AtomicEdit(() =>
        {
            doc.Notes.RemoveAt(1);
            Require(doc.Spellings[1] == "C");
            doc.AtomicEdit(() => doc.Notes.RemoveAt(1));
            Require(events.Count == 0 && doc.Spellings.SequenceEqual(["A", "D"]));
        });
        Require(events.SequenceEqual(["notes", "spellings", "notes", "spellings"]) && batches == 1);
        Require(h.Undo() == UndoResult.Applied && !h.CanUndo && doc.Spellings.Count == 4);
        Require(h.Redo() == UndoResult.Applied && doc.Spellings.SequenceEqual(["A", "D"]));
        Require(r.Changes.Count == 6);
        var saved = r.Changes[1];
        Require(saved.Undo() && doc.Spellings.SequenceEqual(["A", "C", "D"]) && doc.Notes.Count == 3);
        saved.Apply(doc);
        Require(doc.Spellings.SequenceEqual(["A", "D"]) && calls.SequenceEqual(["b", "c"]));
        try
        {
            doc.AtomicEdit(() => { try { doc.Name = "bad"; } catch (ArgumentException error) when (error == abort) { } });
            throw new Exception("Swallowed rule failure committed");
        }
        catch (ArgumentException error) when (error == abort) { Require(doc.Key == null); }
        using var cycle = doc.VmfChanges.Maintain("key", _ => doc.Name = "cycle");
        try { doc.AtomicEdit(() => doc.Name = " new "); throw new Exception("Cycle not detected"); }
        catch (InvalidOperationException) { Require(doc.Name == null && doc.Key == null); }
    }

    private static void MaintainedChildren()
    {
        var root = new Queries.Panel();
        var child = new Queries.Reading();
        var abort = new ArgumentException("cancel");
        using var names = child.VmfChanges.Maintain("name", _ => child.Key = child.Name!.Trim());
        using var items = root.VmfChanges.Maintain("readings", _ =>
        {
            if (root.Readings.Count == 0) root.Metadata.RemoveAt(0);
            else root.Metadata.Add(new Queries.Reading { Name = "literal" });
        });
        using var history = UndoHistory.Open(root);
        using (root.VmfChanges.AddListener(_ => throw abort))
        {
            try
            {
                root.AtomicEdit(() => { root.Readings.Add(child); child.Name = " next "; });
                throw new Exception("Missing listener failure");
            }
            catch (ArgumentException error) when (error == abort) { }
        }
        var original = root.Metadata[0] ?? throw new Exception("Missing maintained child");
        Require(child.Key == "next" && original.Name == "literal");
        try { root.AtomicEdit(() => { root.Readings.RemoveAt(0); throw abort; }); throw new Exception("Missing rollback"); }
        catch (ArgumentException error) when (error == abort) { }
        Require(ReferenceEquals(root.Readings[0], child) && ReferenceEquals(root.Metadata[0], original));
        Require(history.Undo() == UndoResult.Applied && !history.CanUndo && child.Key == null);
        Require(root.Readings.Count == 0 && root.Metadata.Count == 0);
        Require(history.Redo() == UndoResult.Applied && ReferenceEquals(root.Metadata[0], original));
        Require(child.Key == "next" && original.Name == "literal");
    }

    private static void OutsideOwner()
    {
        var root = new Queries.Panel();
        var other = new Queries.Panel();
        var foreign = new Queries.Reading();
        other.Readings.Add(foreign);
        using var rule = root.VmfChanges.Maintain("readings", _ => root.Metadata.Add(foreign));
        try
        {
            root.AtomicEdit(() => root.Readings.Add(new Queries.Reading()));
            throw new Exception("Rule changed a different owner");
        }
        catch (InvalidOperationException)
        {
            Require(root.Readings.Count == 0 && root.Metadata.Count == 0 && ReferenceEquals(other.Readings[0], foreign));
        }
    }

    internal static void Check()
    {
        Maintenance();
        ObserveNewChild();
        MaintainedSlot(false);
        MaintainedSlot(true);
        SlotTransfer();
        MaintainedChildren();
        OutsideOwner();
        DelegatedQueries();
        ListMinima();
        SynchronousCallbacks();
        Membership();
        KeyedEdits.Check();
        Opposites();
        MembershipJournal();
        try
        {
            new Eu.Mihosoft.Vmf.Portable.Collections.Catalog().AtomicEdit(
                () => throw new Exception("Unsupported root entered the body"));
            throw new Exception("Unsupported root accepted");
        }
        catch (NotSupportedException) { }

        var root = new Node();
        var left = new Node();
        var right = new Node();
        var child = new Node { Name = "Draft" };
        var sibling = new Node();
        root.Children.AddRange([left, right]);
        var original = left.Children;
        original.AddRange([sibling, child, new Node()]);
        List<string> events = [];
        List<string> routes = [];
        using var from = left.VmfChanges.AddListener(c => { if (c.PropertyName == "name") routes.Add("left"); });
        using var to = right.VmfChanges.AddListener(c => { if (c.PropertyName == "name") routes.Add("right"); });
        List<bool> batches = [];
        using var raw = original.AddListener(_ => events.Add("list:" + child.Name));
        using var local = child.VmfChanges.AddListener(_ => events.Add("child:" + child.Name));
        using var recursive = root.VmfChanges.AddListener(_ => events.Add("root:" + child.Name));
        using var completed = root.VmfChanges.AfterEdit(b => batches.Add(b.Failure is not null));
        var cancel = new InvalidOperationException("cancel");
        using (var history = UndoHistory.Open(root))
        using (var recorder = ChangeRecorder.Open(root))
        {
            void Move()
            {
                child.Name = "Moving";
                child.Parent = right;
                root.AtomicEdit(() => child.Name = "Moved");
                Require(child.Parent == right && right.Children[0] == child);
                Require(original.Count == 2 && events.Count == 0 && batches.Count == 0);
            }
            try
            {
                root.AtomicEdit(() =>
                {
                    Move();
                    original.RemoveAt(0);
                    right.Children.Clear();
                    throw cancel;
                });
                throw new Exception("Missing failure");
            }
            catch (InvalidOperationException ex) when (ex == cancel) { }
            Require(events.Count == 0 && batches.Count == 0 && recorder.Changes.Count == 0 && !history.CanUndo);
            Require(original == left.Children && original.Count == 3 && original[1] == child);
            Require(child.Parent == left && sibling.Parent == left && right.Children.Count == 0 && child.Name == "Draft");
            root.AtomicEdit(Move);
            Require(batches.SequenceEqual([false]) && events.Contains("list:Moved"));
            Require(events.Contains("child:Moved") && events.Contains("root:Moved"));
            Require(events.All(e => e.EndsWith(":Moved", StringComparison.Ordinal)));
            Require(routes.SequenceEqual(["left", "right"]));
            Require(history.Undo() == UndoResult.Applied && !history.CanUndo);
            Require(child.Parent == left && original[1] == child && child.Name == "Draft");
            Require(history.Redo() == UndoResult.Applied && child.Parent == right && child.Name == "Moved" && batches.Count == 3);
            try
            {
                root.AtomicEdit(() => { child.Name = "Bad"; root.Parent = child; });
                throw new Exception("cycle accepted");
            }
            catch (ArgumentException) { Require(child.Name == "Moved"); }
        }

        var last = new Box();
        var inner = new Box { Inner = last };
        var box = new Box { Inner = inner };
        using (var history = UndoHistory.Open(box))
        {
            try { box.AtomicEdit(() => { box.Inner = last; throw cancel; }); }
            catch (InvalidOperationException ex) when (ex == cancel) { }
            Require(inner.Outer == box && box.Inner == inner && inner.Inner == last && last.Outer == inner && !history.CanUndo);
            box.AtomicEdit(() => box.Inner = last);
            Require(box.Inner == last && last.Outer == box && inner.Outer == null);
            Require(history.Undo() == UndoResult.Applied && inner.Inner == last && box.Inner == inner);
            box.Edit(() => box.Inner = last);
            Require(history.Undo() == UndoResult.Applied && inner.Inner == last && box.Inner == inner);
        }

        var catalog = new Catalog();
        var tool = new Tool();
        using (var index = Eu.Mihosoft.Vmf.Portable.Documents.ModelSnapshot.Reflection.IndexReferences(catalog))
        {
            try
            {
                catalog.AtomicEdit(() =>
                {
                    catalog.Favorite = tool;
                    catalog.Highlights.Add(tool);
                    Require(index.FindUsages(tool).Count == 2);
                    throw cancel;
                });
            }
            catch (InvalidOperationException ex) when (ex == cancel) { }
            Require(index.FindUsages(tool).Count == 0 && catalog.Favorite is null && catalog.Highlights.Count == 0);
        }
        var tags = catalog.Tags;
        tags.AddRange(["a", "b", "c"]);
        using (var history = UndoHistory.Open(catalog))
        {
            try
            {
                catalog.AtomicEdit(() => { tags[0] = "q"; tags.Insert(0, "x"); tags.RemoveAt(2); throw cancel; });
            }
            catch (InvalidOperationException ex) when (ex == cancel) { }
            Require(tags.SequenceEqual(["a", "b", "c"]) && !history.CanUndo);
            catalog.AtomicEdit(() => { tags.Add("d"); tags.RemoveAt(1); });
            Require(history.Undo() == UndoResult.Applied && tags.SequenceEqual(["a", "b", "c"]));
        }
    }
}

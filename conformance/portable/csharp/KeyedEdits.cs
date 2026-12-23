using Members = Eu.Mihosoft.Vmf.Portable.Collections;
using Mihosoft.Vmf.Runtime;

namespace Vmf.Portable;

// Shared by the portable runner and the NativeAOT consumer.
internal static class KeyedEdits
{
    private static void Require(bool ok, [System.Runtime.CompilerServices.CallerLineNumber] int line = 0)
    {
        if (!ok) throw new Exception($"Keyed edit invariant at {line}");
    }

    internal static void Check()
    {
        var root = new Members.Inventory();
        var left = new Members.Stock();
        var right = new Members.Stock();
        root.Stores.AddRange([left, right]);
        var one = new Members.Product { Sku = "a" };
        var two = new Members.Product { Sku = "b" };
        left.Items.AddRange([one, two]);
        right.Items.Add(new Members.Product { Sku = "c" });
        var x = new Members.Item();
        var y = new Members.Item();
        var z = new Members.Item();
        var first = new Members.Binding { Target = x };
        var second = new Members.Binding { Target = y };
        left.Bindings.Add(first);
        left.Bindings.Add(second);
        var positive = new Members.Rate();
        var negative = new Members.Rate { Code = -0.0 };
        var nan = new Members.Rate { Code = double.NaN };
        root.Rates.AddRange([positive, nan]);
        int events = 0, batches = 0;
        root.VmfChanges.AddListener(_ => events++);
        root.VmfChanges.AfterEdit(_ => batches++);

        void Edit()
        {
            one.Sku = "new";
            right.Items.Add(one);
            first.Target = z;
            root.Rates.Add(negative);
            Require(one.Stock == right && right.FindItemsBySku("new") == one);
            Require(left.FindBindingsByTarget(x) == null && left.FindBindingsByTarget(z) == first);
            Require(root.FindRatesByCode(-0.0) == negative && root.FindRatesByCode(0.0) == positive);
            Require(events == 0 && batches == 0);
        }
        void Restored()
        {
            Require(one.Stock == left && left.Items[0] == one && left.Items[1] == two);
            Require(left.FindItemsBySku("a") == one && right.Items.Count == 1);
            Require(left.FindBindingsByTarget(x) == first && left.FindBindingsByTarget(y) == second);
            Require(root.FindRatesByCode(-0.0) == null && root.FindRatesByCode(double.NaN) == nan);
        }

        using (var history = UndoHistory.Open(root))
        using (var recorder = ChangeRecorder.Open(root))
        {
            foreach (Action invalid in new Action[] {
                () => one.Sku = "c", () => one.Sku = null, () => first.Target = y,
                () => left.Items.Add(new Members.Product { Sku = "b" }), () => right.Items.Add(new Members.Product()),
                () => { two.Sku = "c"; right.Items.Add(two); },
                () => negative.Code = 0.0, () => negative.Code = double.NaN
            })
            {
                try { root.AtomicEdit(() => { Edit(); invalid(); }); throw new Exception("Invalid key accepted"); }
                catch (ArgumentException) { Restored(); }
                Require(events == 0 && batches == 0 && recorder.Changes.Count == 0 && !history.CanUndo);
            }
            root.AtomicEdit(Edit);
            Require(batches == 1 && history.Undo() == UndoResult.Applied && !history.CanUndo);
            Restored();
            Require(history.Redo() == UndoResult.Applied && one.Stock == right && first.Target == z);
        }
        var saved = ChangeRecorder.Capture(root, () => root.AtomicEdit(() => {
            one.Sku = "free";
            one.Stock = left;
        }));
        Require(saved.CanUndo);
        right.Items.Add(new Members.Product { Sku = "new" });
        events = 0;
        Require(!saved.CanUndo && !saved.Undo());
        Require(events == 0 && one.Stock == left && left.FindItemsBySku("free") == one);
    }
}

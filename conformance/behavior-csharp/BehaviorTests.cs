using System.Text.Json.Nodes;
using Eu.Mihosoft.Vmf.Conformance.Behavior;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public class BehaviorTests
{

    [Fact]
    public void PerInstanceReplacementAffectsNativeEditsAndResetsOnCopyAndInterchange()
    {
        var gauge = MutableGauge.NewBuilder().WithBase(13).Build();
        var independent = new MutableGauge();
        var type = ModelSnapshot.TypeCatalog.TypeOf(gauge)!;
        var primitive = type.FindMethod("adjust", typeof(int))!;
        var boxed = type.FindMethod("adjust", typeof(int?))!;
        Assert.Equal(15, primitive.Invoke(gauge, 2));
        Assert.Equal(11, boxed.Invoke(gauge, 2));
        Assert.Null(type.FindMethod("getBase"));
        Assert.Null(type.FindMethod("onMutableGaugeInstantiated"));
        Assert.Throws<ArgumentException>(() => primitive.Invoke(gauge.AsReadOnly(), 2));
        var updates = new List<object?>();
        using var listener = gauge.VmfChanges.AddPropertyListener("state", change => updates.Add(change.NewValue));
        gauge.Submit("submitted");
        Assert.Equal("submitted", gauge.Diagnose(true));

        var replacement = new LiveBehavior();
        gauge.ReplaceBehavior(replacement);
        Assert.Equal(200, primitive.Invoke(gauge, 2));
        Assert.Equal(99, boxed.Invoke(gauge, (object?)null));
        Assert.Same(replacement, gauge.BehaviorOverride);
        Assert.Equal(200, gauge.Adjust(2));
        Assert.Equal(99, gauge.Adjust((int?)null));
        Assert.Equal("runtime", gauge.Diagnose(true));
        Assert.Equal(10, independent.Adjust(2));
        Assert.Equal(3, gauge.Sum(8, 8, 8));
        var input = CallResult.NewBuilder().WithText("input").Build();
        Assert.Same(input, gauge.Compose(input, "unused"));
        gauge.Submit("x");
        Assert.Equal(new[] { "submitted", "runtime:x" }, updates);
        Assert.All(replacement.Callers, caller => Assert.Same(gauge, caller));
        Assert.Throws<ArgumentNullException>(() => gauge.ReplaceBehavior(null!));

        var copied = ModelSnapshot.Reflection.DeepCopy(gauge);
        Assert.NotSame(gauge, copied);
        VerifyRestored(copied);
        Assert.Equal(200, gauge.Adjust(2));
        Assert.Same(replacement, gauge.BehaviorOverride);

        string wire = ModelSnapshot.WritePlain(gauge);
        Assert.True(JsonNode.DeepEquals(JsonNode.Parse("""{"base":13,"state":"runtime:x"}"""), JsonNode.Parse(wire)));
        VerifyRestored(ModelSnapshot.ReadPlain<MutableGauge>(wire));
        string? exchange = Environment.GetEnvironmentVariable("VMF_CONFORMANCE_BEHAVIOR");
        if (exchange is not null)
        {
            string javaWire = File.ReadAllText(Path.Combine(exchange, "java-gauge.json"));
            VerifyRestored(ModelSnapshot.ReadPlain<MutableGauge>(javaWire));
            Assert.True(JsonNode.DeepEquals(JsonNode.Parse(javaWire), JsonNode.Parse(wire)));
            File.WriteAllText(Path.Combine(exchange, "csharp-gauge.json"), wire);
        }
    }

    private static void VerifyRestored(MutableGauge gauge)
    {
        Assert.Equal(13, gauge.Base);
        Assert.Equal("runtime:x", gauge.State);
        Assert.Equal(15, gauge.Adjust(2));
        Assert.Equal("runtime:x", gauge.Diagnose(true));
        Assert.Null(gauge.BehaviorOverride);
    }

    private sealed class LiveBehavior : MutableGauge.Behavior
    {
        internal List<MutableGauge> Callers { get; } = [];

        public void OnMutableGaugeInstantiated(MutableGauge caller) => throw new InvalidOperationException("A replacement is not constructed as a model.");

        public int Adjust(MutableGauge caller, int amount)
        {
            Callers.Add(caller);
            return 100 * amount;
        }

        public int? Adjust(MutableGauge caller, int? amount) => amount.HasValue ? 100 * amount : 99;

        public CallResult? Compose(MutableGauge caller, CallResult? input, string? suffix) => input;

        public string? Diagnose(MutableGauge caller, bool verbose) => "runtime";

        public int Sum(MutableGauge caller, int[] values) => values.Length;

        public void Submit(MutableGauge caller, string? text) => caller.State = "runtime:" + text;
    }
}

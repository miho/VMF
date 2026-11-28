using System.Text.Json.Nodes;
using Eu.Mihosoft.Vmf.Conformance.Behaviorhierarchy;
using Xunit;

namespace Vmf.CSharp.Conformance;

public class BehaviorHierarchyTests
{

    [Fact]
    public void CopyAndTypedSnapshotRetainSubtypeDataAndRestoreDefaultBindings()
    {
        var fast = FastEngine.NewBuilder().WithPower(14).WithBonus(40).Build();
        var lookup = IntLookup.NewBuilder().WithValue(5).Build();
        var fleet = EngineFleet.NewBuilder().WithEngines([
            Engine.NewBuilder().WithPower(12).Build(),
            InheritedEngine.NewBuilder().WithPower(13).WithRate(15).Build(),
            fast
        ]).WithLookup(lookup).Build();
        var replacement = new FastReplacement();
        fast.ReplaceBehavior(replacement);
        lookup.ReplaceBehavior(new IntLookupReplacement());
        Assert.Equal(102, fast.Transform(2));
        Assert.Equal(58, lookup.Metric(8));

        var copy = ModelSnapshot.Reflection.DeepCopy(fleet);
        VerifyDefaults(copy);
        Assert.NotSame(fleet, copy);
        for (int index = 0; index < fleet.Engines.Count; index++)
        {
            Assert.NotSame(fleet.Engines[index], copy.Engines[index]);
        }
        Assert.NotSame(fleet.Lookup, copy.Lookup);
        Assert.Same(replacement, fast.BehaviorOverride);
        Assert.Equal(102, fast.Transform(2));

        string wire = ModelSnapshot.WriteWithoutReferences(fleet);
        VerifyDefaults(ModelSnapshot.ReadWithoutReferences<EngineFleet>(wire));
        var document = JsonNode.Parse(wire)!;
        var engines = document["engines"]!.AsArray();
        Assert.Equal(new[] { typeof(Engine).Name, typeof(InheritedEngine).Name, typeof(FastEngine).Name },
            engines.Select(engine => engine!["@vmf-type"]!.GetValue<string>().Split('.').Last()));
        Assert.All(engines, engine =>
        {
            Assert.False(engine!.AsObject().ContainsKey("behavior"));
            Assert.False(engine.AsObject().ContainsKey("behaviorOverride"));
            Assert.False(engine.AsObject().ContainsKey("@vmf-id"));
        });

        string? exchange = Environment.GetEnvironmentVariable("VMF_CONFORMANCE_BEHAVIOR_HIERARCHY");
        if (exchange is null) return;
        string java = File.ReadAllText(Path.Combine(exchange, "java-behavior-hierarchy.json"));
        VerifyDefaults(ModelSnapshot.ReadWithoutReferences<EngineFleet>(java));
        Assert.True(JsonNode.DeepEquals(JsonNode.Parse(java), document));
        File.WriteAllText(Path.Combine(exchange, "csharp-behavior-hierarchy.json"), wire);
    }

    private static void VerifyDefaults(EngineFleet fleet)
    {
        Assert.Equal(3, fleet.Engines.Count);
        var ordinary = Assert.IsType<Engine>(fleet.Engines[0]);
        var inherited = Assert.IsType<InheritedEngine>(fleet.Engines[1]);
        var fast = Assert.IsType<FastEngine>(fleet.Engines[2]);
        Assert.Equal(14, ordinary.Transform(2));
        Assert.Equal(15, inherited.Transform(2));
        Assert.Equal(15, inherited.Rate);
        Assert.Equal(56, fast.Transform(2));
        Assert.Equal("base:14", fast.Label("base"));
        Assert.Equal(40, fast.Bonus);
        Assert.All(fleet.Engines, engine => Assert.Null(engine.BehaviorOverride));
        var lookup = Assert.IsType<IntLookup>(fleet.Lookup);
        Assert.Equal(5, lookup.Value);
        Assert.Equal(13, lookup.Metric(8));
        Assert.Null(lookup.BehaviorOverride);
    }

    private class EngineReplacement : Engine.Behavior
    {
        internal Engine? LastCaller { get; private set; }

        public int Transform(Engine caller, int delta)
        {
            LastCaller = caller;
            return 100 + delta;
        }

        public string? Label(Engine caller, string? prefix)
        {
            LastCaller = caller;
            return prefix + ":override";
        }
    }

    private sealed class FastReplacement : EngineReplacement, FastEngine.Behavior;

    private class LookupReplacement : Lookup<int>.Behavior
    {
        internal Lookup<int>? LastCaller { get; private set; }

        public int Metric(Lookup<int> caller, int delta)
        {
            LastCaller = caller;
            return 10 * (caller.Value ?? 0) + delta;
        }
    }

    private sealed class IntLookupReplacement : LookupReplacement, IntLookup.Behavior;
}

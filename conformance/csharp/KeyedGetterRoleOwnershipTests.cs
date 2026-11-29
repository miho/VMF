using System.Text.Json.Nodes;
using Eu.Mihosoft.Vmf.Conformance.Traits;
using Xunit;

namespace Vmf.CSharp.Conformance;

public sealed class KeyedGetterRoleOwnershipTests
{

    [Fact]
    public void AReadOnlyAliasCanFindAndRemoveItsKeyedEntry()
    {
        var folder = new KeyedFolder();
        var task = KeyedTask.NewBuilder().WithKey("task").Build();
        folder.Entries.Add(task);
        var projected = folder.AsReadOnly().FindEntriesByKey("task")!;
        bool foundAlias = folder.Entries.Contains(projected);
        Assert.True(foundAlias);
        Assert.Equal(0, folder.Entries.IndexOf(projected));
        Assert.Contains(projected, folder.AsReadOnly().Entries);
        Assert.True(folder.Entries.Remove(projected));
        Assert.Empty(folder.Entries);
        Assert.Null(folder.FindEntriesByKey("task"));
        Assert.Null(folder.AsReadOnly().FindEntriesByKey("task"));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public void KeyedOwningRoleExchangesConcreteSubtypesAndAliases(bool references)
    {
        var task = KeyedTask.NewBuilder().WithTaskId("T").Build();
        var note = KeyedNote.NewBuilder().WithKey("note").WithMessage("M").Build();
        var folder = KeyedFolder.NewBuilder().WithEntries([task, note]).WithSelected(task).Build();
        string document = references ? ModelSnapshot.Write(folder) : ModelSnapshot.WriteWithoutReferences(folder, global::Mihosoft.Vmf.Runtime.ReferenceMode.Omit);
        KeyedFolder Read(string input) => references ? ModelSnapshot.Read<KeyedFolder>(input)
            : ModelSnapshot.ReadWithoutReferences<KeyedFolder>(input);
        Verify(Read(document), references);

        if (Environment.GetEnvironmentVariable("VMF_CONFORMANCE_TRAITS") is { } exchange)
        {
            string suffix = references ? "reference" : "values";
            string java = File.ReadAllText(Path.Combine(exchange, $"java-keyed-getter-role-{suffix}.json"));
            Assert.True(JsonNode.DeepEquals(JsonNode.Parse(document), JsonNode.Parse(java)));
            Verify(Read(java), references);
            File.WriteAllText(Path.Combine(exchange, $"csharp-keyed-getter-role-{suffix}.json"), document);
        }
    }

    private static void Verify(KeyedFolder folder, bool references)
    {
        var task = Assert.IsType<KeyedTask>(folder.FindEntriesByKey("reset"));
        var note = Assert.IsType<KeyedNote>(folder.FindEntriesByKey("note"));
        Assert.Equal("T", task.TaskId);
        Assert.Equal("M", note.Message);
        Assert.Same(task.AsReadOnly(), folder.AsReadOnly().FindEntriesByKey("reset"));
        Assert.Same(references ? task : null, folder.Selected);
    }
}

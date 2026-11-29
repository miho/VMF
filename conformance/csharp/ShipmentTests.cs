using Eu.Mihosoft.Vmf.Conformance.Hierarchy;
using Mihosoft.Vmf.Runtime;
using Xunit;

namespace Vmf.CSharp.Conformance;

public sealed class ShipmentTests
{
    private static readonly JournalBinding Binding = new("open-shipment", 1, value => value switch
    {
        DepotShipment shipment => shipment.Id!,
        Parcel parcel => parcel.Id!,
        Inspection inspection => inspection.Id!,
        _ => throw new ArgumentException("Unexpected shipment model.", nameof(value)),
    });

    [Theory]
    [InlineData("json")]
    [InlineData("yaml")]
    [InlineData("xml")]
    public void BothOwnershipSlotsAndTheirAliasesSurviveJournalExchange(string format)
    {
        var initial = NewShipment();
        var journal = JournalRecorder<DepotShipment>.RecordFrame(NewShipment(), ModelSnapshot.Registry, Binding,
            "initial", 30, model =>
            {
                Shipment<TrackedParcel, ParcelInspection> open = model;
                open.Inspections.Move(1, 0);
                ((IInspectionDeck<ParcelInspection>)open).LatestInspection = open.Inspections[0];
                ((IParcelSelection<TrackedParcel>)open).History[1] = open.Parcels[0];
            });
        (Func<DepotShipment, string> WriteSnapshot, Func<string, DepotShipment> ReadSnapshot,
            Func<ChangeJournal, string> WriteJournal, Func<string, ChangeJournal> ReadJournal) codecs = format switch
        {
            "json" => (ModelSnapshot.Write, ModelSnapshot.Read<DepotShipment>, JournalJson.Write, JournalJson.Read),
            "yaml" => (ModelSnapshot.WriteYaml, ModelSnapshot.ReadYaml<DepotShipment>, JournalYaml.Write, JournalYaml.Read),
            "xml" => (ModelSnapshot.WriteXml, ModelSnapshot.ReadXml<DepotShipment>, JournalXml.Write, JournalXml.Read),
            _ => throw new ArgumentOutOfRangeException(nameof(format)),
        };
        string checkpoint = codecs.WriteSnapshot(initial);
        string edits = codecs.WriteJournal(journal);
        Verify(checkpoint, edits);
        if (Environment.GetEnvironmentVariable("VMF_CONFORMANCE_HIERARCHY") is { } directory)
        {
            string PathFor(string author, string kind) => Path.Combine(directory, $"{author}-shipment-{kind}.{format}");
            Verify(File.ReadAllText(PathFor("java", "checkpoint")), File.ReadAllText(PathFor("java", "journal")));
            File.WriteAllText(PathFor("csharp", "checkpoint"), checkpoint);
            File.WriteAllText(PathFor("csharp", "journal"), edits);
        }

        void Verify(string saved, string changes)
        {
            var original = codecs.ReadSnapshot(saved);
            Assert.Same(original.Parcels[0], original.Selected);
            Assert.Same(original.Selected, original.History[0]);
            Assert.Same(original.Selected, original.History[2]);
            var loaded = codecs.ReadJournal(changes);
            Assert.Equal(1, loaded.WireVersion);
            var restored = JournalReplayer.Replay(original, Binding, "initial", loaded, ModelSnapshot.Registry);
            Assert.Equal(new[] { "follow-up", "report" }, restored.Inspections.Select(report => report.Id));
            Assert.Same(restored.Inspections[0], restored.LatestInspection);
            Assert.Same(restored.Parcels[0], restored.History[1]);
            Assert.Equal("report", original.Inspections[0].Id);
            Assert.Same(original.Inspections[0], original.LatestInspection);
            Assert.Null(original.History[1]);
        }
    }

    private static DepotShipment NewShipment()
    {
        var parcel = new TrackedParcel { Id = "parcel", TrackingCode = "T-1" };
        var first = new ParcelInspection { Id = "report", Cleared = true };
        var next = new ParcelInspection { Id = "follow-up" };
        return DepotShipment.NewBuilder().WithId("depot").WithParcels([parcel]).WithSelected(parcel)
            .WithHistory([parcel, null, parcel]).WithInspections([first, next]).WithLatestInspection(first).Build();
    }
}

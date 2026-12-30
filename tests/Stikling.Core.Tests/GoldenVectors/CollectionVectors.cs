using System.Globalization;
using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Sync;
using Stikling.Core.Text;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void MainCollection()
    {
        var cases = new List<Case>();
        var shared = new RegisteredCollection(Id(1), "Shared", CollectionRole.Editor, false, false);
        var home = new RegisteredCollection(Id(2), "Home", CollectionRole.Editor, true, true);

        void Add(string name, Guid? storedMain, params RegisteredCollection[] mine)
        {
            var update = CollectionRegistry.Merge(null, Id(3), null, mine, storedMain);
            var collections = mine.Select(c => new { c.Id, c.IsOwner });
            cases.Add(new(name, new { storedMain, collections }, update.MainCollectionId));
        }

        Add("nothing to open", null);
        Add("empty response with stored main", shared.Id);
        Add("first owned", null, shared, home, home with { Id = Id(4) });
        Add("first without an owner", null, shared, shared with { Id = Id(4) });
        Add("still in the stored collection", shared.Id, home, shared);
        Add("stored collection gone", Id(4), shared, home);
        Check("main-collection.json", "The main collection chosen by CollectionRegistry.Merge.", cases);
    }

    [Fact]
    public void CollectionNaming()
    {
        var cases = new List<Case>();

        void Add(string name, string collection, bool yours, bool isOwner, string? ownerName, string? personName, string language)
        {
            object Written(CollectionLabel? label) => new
            {
                label?.Kind,
                label?.Text,
                possessive = label?.Kind == CollectionLabelKind.Owners
                    ? Possessive.Of(label.Value.Text, CultureInfo.GetCultureInfo(language))
                    : null,
            };

            var listed = CollectionNames.Label(collection, isOwner, ownerName);
            var copy = new DeviceCopy(Id(1), CollectionId: Id(2), Subject: "person", IsOwner: isOwner,
                Name: collection, OwnerName: ownerName, PersonName: personName);
            cases.Add(new(name, new { name = collection, yours, isOwner, ownerName, personName, language },
                new { listed = Written(listed), copy = Written(copy.LabelFor(yours ? "person" : "someone else")) }));
        }

        Add("a name someone chose", "Greenhouse", false, false, "Anna", null, "en");
        Add("own default", "My plants", true, true, "Sam", "Sam", "en");
        Add("own default in another case", " my PLANTS ", true, true, null, null, "da");
        Add("another's default", "My plants", false, false, "Anna", "Sam", "en");
        Add("another's default in Danish", "My plants", false, false, " Anna ", "Sam", "da");
        Add("Danish name ending in s", "My plants", false, false, "Jens", null, "da");
        Add("Danish name ending in x", "My plants", false, false, "Alex", null, "da");
        Add("Danish name ending in capital Z", "My plants", false, false, "LIZ", null, "da");
        Add("English name ending in s", "My plants", false, false, "Jens", null, "en");
        Add("owner without a name", "My plants", false, false, null, "Sam", "en");
        Add("owner with a blank name", "My plants", false, false, "  ", "Sam", "da");
        Add("copy of another person's own collection", "My plants", false, true, null, "Sam", "en");
        Add("copy of another person's own collection without a name", "My plants", false, true, "Anna", null, "da");
        Check("collection-names.json", "What CollectionNames.Label and DeviceCopy.LabelFor call a collection, with Possessive.Of.", cases);
    }

    [Fact]
    public void MaySend()
    {
        var personId = Id(2);
        var id = Id(1);
        var updatedAt = Now;
        var cases = new List<Case>();

        void Add(string name, string kind, object record)
        {
            var data = Json(record);
            var expected = Enum.GetValues<CollectionRole>().ToDictionary(role => role.ToString(),
                role => HelperSync.MaySend(kind, data, new MemberAccess(personId, role, false, false)));
            cases.Add(new(name, new { kind, personId, data }, expected));
        }

        foreach (var kind in SyncKinds.All.Order(StringComparer.Ordinal))
        {
            object Entry(Guid? createdBy) => kind == "timeline"
                ? new { id, updatedAt, createdBy, kind = "Note" }
                : new { id, updatedAt, createdBy };
            Add($"own {kind}", kind, Entry(personId));
            if (HelperSync.Kinds.Contains(kind))
            {
                Add($"another person's {kind}", kind, Entry(Id(3)));
                Add($"null creator on {kind}", kind, Entry(null));
                Add($"missing creator on {kind}", kind, new { id, updatedAt, kind = "Note" });
            }
        }

        var createdBy = personId;
        var deletedAt = Now;
        Add("unknown store", "futureKind", new { id, updatedAt, createdBy });
        Add("store case", "Photos", new { id, updatedAt, createdBy });
        Add("non-object", "photos", Array.Empty<int>());
        Add("invalid creator", "careLogs", new { id, updatedAt, createdBy = "unknown" });
        Add("numeric creator", "photos", new { id, updatedAt, createdBy = 2 });
        Add("no timeline kind", "timeline", new { id, updatedAt, createdBy });
        Add("change", "timeline", new { id, updatedAt, createdBy, kind = "Change" });
        Add("lowercase note", "timeline", new { id, updatedAt, createdBy, kind = "note" });
        Add("numeric kind", "timeline", new { id, updatedAt, createdBy, kind = 0 });
        Add("conflicting kinds", "timeline", JsonElement.Parse(
            $$"""{"id":"{{id}}","updatedAt":"{{updatedAt:O}}","createdBy":"{{createdBy}}","kind":"Note","Kind":"Change"}"""));
        Add("deleted change", "timeline", new { id, updatedAt, createdBy, deletedAt, kind = "Change" });
        Add("deleted note", "timeline", new { id, updatedAt, createdBy, deletedAt, kind = "Note" });
        Add("deleted with no kind", "timeline", new { id, updatedAt, createdBy, deletedAt });
        Add("deleted with null kind", "timeline", new { id, updatedAt, createdBy, deletedAt, kind = (string?)null });
        Add("stripped deletion", "timeline", new { id, updatedAt, deletedAt });
        Check("may-send.json", "Whether each role may send this record according to HelperSync.MaySend.", cases);
    }

    [Fact]
    public void MergeTargets()
    {
        var cases = new List<Case>();
        static JsonElement Row(int n, int? into = null, int age = 1, bool deleted = true) => Json(new
        {
            id = Id(n), name = $"Name {n}", createdAt = Now.AddDays(-age), updatedAt = Now,
            deletedAt = deleted ? Now : (DateTimeOffset?)null, mergedIntoId = into.HasValue ? Id(into.Value) : (Guid?)null
        });

        void Find(string name, params JsonElement[] records)
        {
            var id = Id(1);
            cases.Add(new(name, new { id, records }, new
            {
                places = new Places(records.Select(Read<Place>)).Find(id)?.Id,
                sellers = new SellerList(records.Select(Read<Seller>)).Find(id)?.Id
            }));
        }

        Find("live record takes precedence over a pointer", Row(1, 2, deleted: false), Row(2, deleted: false));
        Find("chain", Row(1, 2), Row(2, 3), Row(3, deleted: false));
        Find("target missing", Row(1, 2));
        Find("target deleted", Row(1, 2), Row(2));
        Find("self reference", Row(1, 1));
        Find("oldest in a cycle", Row(1, 2), Row(2, 1, age: 2));
        Find("tie by id within the cycle only", Row(1, 3, age: 5), Row(3, 2), Row(2, 3));
        Check("merge-targets.json", "The id Places.Find and SellerList.Find resolve for the same records.", cases);
    }

    [Fact]
    public void Restore()
    {
        static JsonElement SellerRow(int n, string name, DateTimeOffset at, bool deleted = false) => Json(new
        {
            id = Id(n), name, kind = "Shop", createdAt = Now.AddYears(-1), updatedAt = at,
            deletedAt = deleted ? at : (DateTimeOffset?)null, extra = "kept"
        });

        static Case Merge(string name, JsonElement[] existing, JsonElement[] incoming)
        {
            // Merge changes the incoming timestamp when restoring a deletion. Keep the original JSON as input.
            var result = BackupMerge.Merge(existing.Select(Read<Seller>), incoming.Select(Read<Seller>), Now);
            return new(name, new { now = Now, existing, incoming },
                new { result.ToSave, result.Counts, result.RestoredIds });
        }

        var old = SellerRow(1, "Old", Now.AddDays(-5));
        var fresh = SellerRow(1, "Fresh", Now.AddDays(-1));
        var deleted = SellerRow(1, "Removed", Now.AddDays(-2), deleted: true);
        Check("backup-merge.json", "Merging a backup of sellers into the local collection.", [
            Merge("nothing to restore", [fresh], []),
            Merge("newer backup deletion", [old], [deleted]),
            Merge("older backup deletion", [fresh], [deleted]),
            Merge("equal time keeps local", [fresh], [SellerRow(1, "Z", Now.AddDays(-1))]),
            Merge("Inferred names use the sync tie breaker.", [SellerRow(1, "A", DateTimeOffset.UnixEpoch)],
                [SellerRow(1, "Z", DateTimeOffset.UnixEpoch)]),
            Merge("Restore brings back an inferred seller deleted here.", [deleted], [SellerRow(1, "Old", DateTimeOffset.UnixEpoch)]),
            Merge("deleted since backup", [deleted], [old]),
            Merge("restore at deletion time", [SellerRow(1, "Gone", Now, true)], [old]),
            Merge("clock behind deletion", [SellerRow(1, "Gone", Now.AddHours(1), true)], [old]),
            Merge("later incoming timestamp survives restore", [deleted], [SellerRow(1, "Ahead", Now.AddHours(1))]),
            Merge("duplicate ids take newest then first on ties", [], [old, fresh, SellerRow(1, "Tie", Now.AddDays(-1))]),
            Merge("mixed changes and duplicate ids",
                [deleted, SellerRow(2, "Old", Now.AddDays(-3)), SellerRow(3, "Local", Now)],
                [old, SellerRow(4, "Added", Now), SellerRow(2, "Changed", Now), SellerRow(3, "Older", Now.AddDays(-1)), fresh])
        ]);
    }
}

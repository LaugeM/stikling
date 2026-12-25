using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void SyncLimitsAndFields()
    {
        Check("sync-rules.json", "Limits, fields kept on deletion, kinds that support merging and kinds that keep their name.", [
            new Case("shared rules", new { }, new
            {
                maxAheadSeconds = (long)SyncRules.MaxAhead.TotalSeconds,
                SyncRules.MaxRecordLength, SyncRules.KeptWhenDeleted, SyncRules.MergeableKinds,
                SyncRules.NamedWhenDeletedKinds, SyncRules.MaxKeptNameLength
            })
        ]);
    }

    [Fact]
    public void Replaces()
    {
        static RecordStamp Stamp(string json)
        {
            Assert.True(RecordStamp.TryRead(JsonElement.Parse(json), out var stamp));
            return stamp;
        }

        static Case Compare(string name, string incoming, string current) =>
            new(name, new { incoming, current }, SyncRules.Replaces(Stamp(incoming), incoming, Stamp(current), current));

        string Record(string fields, DateTimeOffset? at = null) =>
            $$"""{"id":"{{Id(1)}}","updatedAt":"{{at ?? Now:O}}",{{fields}}}""";
        string Container(int owned, string name = "\"Jar\"") =>
            Record($"\"forPropagation\":true,\"owned\":{owned},\"name\":{name}", DateTimeOffset.UnixEpoch);

        var a = Record("\"name\":\"A\"");
        var z = Record("\"name\":\"Z\"");
        var deleted = Record($"\"deletedAt\":\"{Now:O}\"");
        Check("replaces.json", "Whether the incoming version replaces the current one.", [
            Compare("newer by one tick", Record("\"name\":\"A\"", Now.AddTicks(1)), z),
            Compare("older by one tick", Record("\"name\":\"Z\"", Now.AddTicks(-1)), a),
            Compare("newer deletion", deleted, Record("\"name\":\"A\"", Now.AddDays(-1))),
            Compare("deletion has no special priority at a tie", deleted, a),
            Compare("identical", a, a),
            Compare("last name wins", z, a),
            Compare("first name loses", a, z),
            Compare("equal instants with different offsets still compare the JSON",
                Record("\"name\":\"A\"", Now.ToOffset(TimeSpan.FromHours(2))), a),
            Compare("spacing and key order", $$"""{ "name": "A", "updatedAt": "{{Now:O}}", "id": "{{Id(1)}}" }""", a),
            Compare("reordered keys cannot win a tie", a, $$"""{ "name": "A", "updatedAt": "{{Now:O}}", "id": "{{Id(1)}}" }"""),
            Compare("nested keys and escapes inside an array",
                Record(""" "items":[{ "z":2, "a":"\u00e6" }]"""), Record(""" "items":[{"a":"æ","z":2}]""")),
            Compare("nested key order decides the winner",
                Record(""" "data":{"z":0,"a":2}"""), Record(""" "data":{"z":9,"a":1}""")),
            Compare("last duplicate key counts", Record("\"name\":\"Z\",\"name\":\"A\""), a),
            Compare("second value wins when a key repeats", Record("\"name\":\"A\",\"name\":\"Z\""), a),
            Compare("an inferred container with count 2 loses to count 10", Container(2), Container(10)),
            Compare("an inferred container with count 9 loses to count 10", Container(9), Container(10)),
            Compare("an inferred container with count 10 beats count 2", Container(10), Container(2)),
            Compare("an inferred container with count 10 beats count 9", Container(10), Container(9)),
            Compare("a text true is not an inferred-container flag", Container(9),
                Record("\"forPropagation\":\"true\",\"owned\":10", DateTimeOffset.UnixEpoch)),
            Compare("a larger count wins across repaired container names", Container(10, "\"a\\ufffd\""),
                Container(9, "\"a\\ud800\"")),
            Compare("a larger count wins beside a field whose name is half a surrogate pair",
                Record(@"""\ud800"":1,""forPropagation"":true,""owned"":10", DateTimeOffset.UnixEpoch), Container(9)),
            Compare("equal container counts with repaired names do not replace each other",
                Container(10, "\"a\\ufffd\""), Container(10, "\"a\\ud800\"")),
            Compare("equal container counts with repaired names do not replace in reverse",
                Container(10, "\"a\\ud800\""), Container(10, "\"a\\ufffd\"")),
            Compare("array order matters", Record(""" "items":[2,1]"""), Record(""" "items":[1,2]""")),
            Compare("numbers compare as JSON text", Record(""" "n":9"""), Record(""" "n":10""")),
            Compare("half a surrogate pair is the same as the replacement character",
                Record(@"""name"":""a\ud800"""), Record(@"""name"":""a\ufffd""")),
            Compare("the replacement character is the same as half a surrogate pair",
                Record(@"""name"":""a\ufffd"""), Record(@"""name"":""a\udc00""")),
            Compare("half a surrogate pair sorts as the replacement character",
                Record(@"""name"":""\ud800"""), Record(@"""name"":""\ue000""")),
            Compare("half a surrogate pair in a nested name",
                Record(@"""data"":{""\ud800"":2}"), Record(@"""data"":{""\ufffd"":1}")),
            Compare("names that are the same once repaired count once, with the last value",
                Record(@"""\ud800"":1,""\ud801"":2"), Record(@"""\ufffd"":1")),
            Compare("the last of three such names counts, also when the first one comes again",
                Record(@"""\ud800"":1,""\ud801"":2,""\ud800"":3"), Record(@"""\ufffd"":2")),
            Compare("the same in a nested object in a list",
                Record(@"""data"":[{""\ud800"":1,""\ufffd"":2,""\ud800"":3}]"), Record(@"""data"":[{""\ufffd"":2}]")),
            Compare("a half before an escaped backslash and before a whole pair",
                Record(@"""name"":""\ud800\\udc00\ud800\ud83c\udf31"""), Record(@"""name"":""\ufffd\\udc00\ufffd\ud83c\udf31""")),
            Compare("a whole surrogate pair is kept", Record(@"""name"":""\ud83c\udf31"""), Record(@"""name"":""\ufffd""")),
            Compare("escaped non-ASCII sorts before lowercase", Record("\"name\":\"ø\""), Record("\"name\":\"z\""))
        ]);
    }

    [Fact]
    public void Problem()
    {
        Case Validate(string name, object? value)
        {
            var data = Json(value);
            return new(name, new { now = Now, data = data.GetRawText() }, SyncRules.Problem(data, Now));
        }

        var id = Id(1);
        var updatedAt = Now;
        var limit = Now + SyncRules.MaxAhead;
        var size = SyncRules.MaxRecordLength - Json(new { id, updatedAt, notes = "" }).GetRawText().Length;
        Check("problem.json", "The server's reason for refusing a record, or null if valid.", [
            Validate("current", new { id, updatedAt, deletedAt = (string?)null }),
            Validate("no lower time limit", new { id, updatedAt = Now.AddYears(-10) }),
            Validate("at MaxAhead", new { id, updatedAt = limit }),
            Validate("one tick past MaxAhead", new { id, updatedAt = limit.AddTicks(1) }),
            Validate("offset at MaxAhead", new { id, updatedAt = limit.ToOffset(TimeSpan.FromHours(3)) }),
            Validate("future deletion with a current update", new { id, updatedAt, deletedAt = limit.AddDays(1) }),
            Validate("null record", null),
            Validate("array", Array.Empty<int>()),
            Validate("missing id", new { updatedAt }),
            Validate("empty id", new { id = Guid.Empty, updatedAt }),
            Validate("invalid id", new { id = "unknown", updatedAt }),
            Validate("wrong key case", new Dictionary<string, object> { ["ID"] = id, ["updatedAt"] = updatedAt }),
            Validate("missing update", new { id }),
            Validate("invalid update", new { id, updatedAt = "2026-02-29T12:00:00Z" }),
            Validate("numeric update", new { id, updatedAt = 123 }),
            Validate("invalid deletion", new { id, updatedAt, deletedAt = "yesterday" }),
            Validate("at the size limit", new { id, updatedAt, notes = new string('x', size) }),
            Validate("one character over", new { id, updatedAt, notes = new string('x', size + 1) })
        ]);
    }

    [Fact]
    public void Stored()
    {
        var id = Id(1);
        var createdAt = Now.AddYears(-1);
        var updatedAt = Now;
        var deletedAt = Now;
        var mergedIntoId = Id(2);
        var full = new { id, createdAt, updatedAt, deletedAt, name = "Fern", notes = "Yellow leaves", extra = 1 };
        var merged = new { id, createdAt, updatedAt, deletedAt, mergedIntoId, name = "Old name" };

        static Case Store(string name, string kind, object record)
        {
            var data = Json(record);
            return new(name, new { kind, data }, JsonElement.Parse(SyncRules.AsStored(kind, data)));
        }

        Check("as-stored.json", "The record the server keeps after a push.", [
            Store("live record", "plants", new { id, updatedAt, name = "Fern" }),
            Store("deleted record", "plants", full),
            Store("creation absent", "photos", new { id, updatedAt, deletedAt, notes = "Old" }),
            Store("creation null", "plants", new { id, createdAt = (string?)null, updatedAt, deletedAt, notes = "Old" }),
            Store("creation isn't a date", "plants", new { id, createdAt = "yesterday", updatedAt, deletedAt }),
            Store("creation is a number", "plants", new { id, createdAt = 42, updatedAt, deletedAt }),
            Store("deleted place", "places", full),
            Store("null merge target", "sellers", new { id, updatedAt, deletedAt, mergedIntoId = (Guid?)null, name = "Old" }),
            Store("merged place", "places", merged),
            Store("merged seller", "sellers", merged),
            Store("unrelated kind with a merge target", "plants", merged),
            Store("kind is case sensitive", "Places", merged),
            Store("non-null target is not validated here", "places", new { id, updatedAt, deletedAt, mergedIntoId = 42 }),
            Store("own care kind keeps its name", "ownCareKinds", full),
            Store("own measurement kind keeps its name", "ownMeasureKinds", full),
            Store("a merge target does not keep an own kind whole", "ownCareKinds", merged),
            Store("own kinds are case sensitive", "OwnCareKinds", full),
            Store("live own kind", "ownCareKinds", new { id, updatedAt, name = "Misting", color = 3 }),
            Store("name in another casing", "ownCareKinds", new Dictionary<string, object?> { ["id"] = id, ["updatedAt"] = updatedAt, ["deletedAt"] = deletedAt, ["Name"] = "Misting" }),
            Store("last spelling of the name counts", "ownCareKinds", new Dictionary<string, object?> { ["id"] = id, ["updatedAt"] = updatedAt, ["deletedAt"] = deletedAt, ["name"] = "Old", ["NAME"] = "New" }),
            Store("last spelling counts when it is null", "ownCareKinds", new Dictionary<string, object?> { ["id"] = id, ["updatedAt"] = updatedAt, ["deletedAt"] = deletedAt, ["name"] = "Old", ["NAME"] = null }),
            Store("name absent", "ownCareKinds", new { id, updatedAt, deletedAt }),
            Store("name null", "ownMeasureKinds", new { id, updatedAt, deletedAt, name = (string?)null }),
            Store("name empty", "ownMeasureKinds", new { id, updatedAt, deletedAt, name = "" }),
            Store("name blank", "ownMeasureKinds", new { id, updatedAt, deletedAt, name = " \t\u00a0" }),
            Store("name is not text", "ownMeasureKinds", new { id, updatedAt, deletedAt, name = new { notes = "Hidden" } }),
            Store("name keeps its spaces and letters", "ownCareKinds", new { id, updatedAt, deletedAt, name = " Støv \ud83c\udf31 \"af\" " }),
            Store("name at the limit", "ownCareKinds", new { id, updatedAt, deletedAt, name = new string('x', SyncRules.MaxKeptNameLength) }),
            Store("name over the limit", "ownCareKinds", new { id, updatedAt, deletedAt, name = new string('x', SyncRules.MaxKeptNameLength + 1) })
        ]);
    }

    [Fact]
    public async Task ReturningDeletion()
    {
        var id = Id(1);
        var collection = Id(2);
        const string kind = "plants";
        var current = Json(new { id, updatedAt = Now, deletedAt = Now, nickname = "Fern" });
        var stripped = JsonElement.Parse(SyncRules.AsStored(kind, current));
        var live = Json(new { id, updatedAt = Now, nickname = "Fern" });

        async Task<Case> Pull(string name, JsonElement incoming, JsonElement local)
        {
            var store = new FakeSyncStore { State = new SyncState(collection, 0, string.Join(",", SyncKinds.All)) };
            store.Records[(kind, id)] = local;
            var server = new FakeSyncServer { Now = Now };
            server.Add(collection, kind, incoming);
            var result = await new SyncService(store, server).SyncAsync(collection, MemberAccess.Full(Id(3)));
            return new(name, new { kind, incoming, current = local },
                new { result.Received, kept = store.Records[(kind, id)] });
        }

        Check("returning-deletion.json", "What the device keeps after pulling one server record with no pending edits.", [
            await Pull("same deletion preserves the full copy", stripped, current),
            await Pull("same instants in another offset", Json(new { id, updatedAt = Now.ToOffset(TimeSpan.FromHours(1)), deletedAt = Now }), current),
            await Pull("later update of the same deletion", Json(new { id, updatedAt = Now.AddTicks(1), deletedAt = Now }), current),
            await Pull("different deletion at the same update", Json(new { id, updatedAt = Now, deletedAt = Now }),
                Json(new { id, updatedAt = Now, deletedAt = Now.AddTicks(-1), nickname = "Fern" })),
            await Pull("live copies still break ties", Json(new { id, updatedAt = Now, nickname = "Zebra" }), live),
            await Pull("deletion over a live record", stripped, Json(new { id, updatedAt = Now.AddTicks(-1), nickname = "Fern" })),
            await Pull("newer live record restores a deletion", Json(new { id, updatedAt = Now.AddTicks(1), nickname = "Fern" }), current)
        ]);
    }

    [Fact]
    public async Task FirstSettings()
    {
        var theirs = new UserSettings
        {
            CreatedAt = Now.AddDays(-1), UpdatedAt = Now.AddHours(-1), Theme = ThemeMode.Dark, HighContrast = true,
            NotifyOn = NotifyDays.Picked, NotifyWeekdays = [Weekday.Monday], CleanWeeks = 2,
            ExtensionData = new() { ["future"] = Json(new { nested = new[] { 1, 2 } }) }
        };

        // Another device sends its first settings after this one saw there were none.
        async Task<Case> Merge(string name, UserSettings here)
        {
            var store = new FakeSyncStore();
            store.Save(SyncKinds.Settings, here);
            var server = new FakeSyncServer { Now = Now };
            server.BeforePutSettings = () =>
            {
                server.BeforePutSettings = null;
                server.PutSettingsAsync(Json(theirs)).GetAwaiter().GetResult();
            };
            await new SyncService(store, server, new FixedTime(Now)).SyncAsync(Id(2), MemberAccess.Full(Id(3)));
            return new(name, new { local = Json(here), theirs = Json(theirs) }, (await server.GetSettingsAsync())!.Value);
        }

        Check("first-settings.json", "What two devices that both started without settings end up with. The local record holds every field, as the web app saves it.", [
            await Merge("only defaults here", new UserSettings { CreatedAt = Now, UpdatedAt = Now }),
            await Merge("changes here go on top", new UserSettings
            {
                CreatedAt = Now, UpdatedAt = Now, Language = "da", Theme = ThemeMode.Light, DailyRound = true,
                KeepScreenOn = false, CleanWeeks = 6, NotifyAt = new TimeOnly(9, 30), RoundDays = [Weekday.Friday]
            }),
            await Merge("a field that only this device has", new UserSettings
            {
                CreatedAt = Now, UpdatedAt = Now, ExtensionData = new() { ["future"] = Json(false), ["here"] = Json(1) }
            })
        ]);
    }
}

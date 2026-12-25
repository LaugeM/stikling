using System.Text.Json;
using Stikling.Api.Sync;
using Stikling.Core.Models;
using Stikling.Core.Sync;

namespace Stikling.Api.Tests;

/// <summary>How a stored record is repaired before it is sent. Needs no database, so these run without Docker.</summary>
public class SentRecordTests
{
    private const string Id = "11111111-1111-1111-1111-111111111111";
    private const string Photo = "22222222-2222-2222-2222-222222222222";
    private const string Time = "2026-09-28T12:00:00+00:00";
    private const string Start = $$"""{"id":"{{Id}}","updatedAt":"{{Time}}",""";

    // As the web app read a record before StoredJson.WithoutNulls
    private static readonly JsonSerializerOptions OlderApp = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase, PropertyNameCaseInsensitive = true, MaxDepth = 32,
    };

    /// <summary>
    /// What is sent here is what devices were sent before nulls were taken out of lists, letter for letter. A device
    /// that still has that copy can send it again, and it must not replace the stored record. So never change
    /// what is expected here.
    /// </summary>
    [Theory]
    [InlineData("settings", """ "language":"\ud800","roundDays":[null,"Monday"]} """, """ {"id":"11111111-1111-1111-1111-111111111111","updatedAt":"2026-09-28T12:00:00\u002B00:00","language":"\uFFFD"} """)]
    [InlineData("settings", """ "language":"da","theme":"\ud800","roundDays":["Monday",null],"calendarLeaveOut":[null,"checks"]} """, """ {"id":"11111111-1111-1111-1111-111111111111","updatedAt":"2026-09-28T12:00:00\u002B00:00","language":"da","calendarLeaveOut":[null,"checks"]} """)]
    [InlineData("plants", """ "statusSince":"\ud800","arrivalProblems":[null,"Pests"],"tags":[null,"rare"]} """, """ {"id":"11111111-1111-1111-1111-111111111111","updatedAt":"2026-09-28T12:00:00\u002B00:00","arrivalProblems":[null,"Pests"],"tags":[null,"rare"]} """)]
    [InlineData("plants", """ "notes":"\ud800","arrivalProblems":[null,"Pests"],"traits":null} """, """ {"id":"11111111-1111-1111-1111-111111111111","updatedAt":"2026-09-28T12:00:00+00:00","notes":"\ufffd","arrivalProblems":[null,"Pests"],"traits":null} """)]
    [InlineData("timeline", """ "deletedAt":"2026-09-28T12:00:00+00:00","text":"\ud800","photoIds":[null]} """, """ {"id":"11111111-1111-1111-1111-111111111111","updatedAt":"2026-09-28T12:00:00\u002B00:00","deletedAt":"2026-09-28T12:00:00\u002B00:00"} """)]
    public void A_record_that_was_sent_before_is_repaired_the_same_way(string kind, string stored, string expected)
    {
        var record = Start + stored.Trim();

        var sent = SentRecord.Of(kind, record)!.Value.GetRawText();

        Assert.Equal(expected.Trim(), sent);
        Assert.True(SentRecord.IsCopyOf(kind, record, sent));
        ReadByAnOlderApp(kind, sent);
    }

    [Fact]
    public void A_record_that_was_held_back_for_a_null_in_a_list_of_ids_is_sent_without_it()
    {
        var record = Start + $$"""
            "text":"\ud800","createdBy":"\ud800","PhotoIds":[null,"{{Photo}}"],"edits":null,"lines":[{"key":"MovedFromTo","args":[null,{"text":"Kitchen"}]}],"future":[null]}
            """;

        var sent = SentRecord.Of("timeline", record)!.Value;

        Assert.Equal([Guid.Parse(Photo)], Assert.IsType<TimelineEntry>(ReadByAnOlderApp("timeline", sent.GetRawText())).PhotoIds);
        Assert.Equal(2, sent.GetProperty("lines")[0].GetProperty("args").GetArrayLength());
        Assert.Equal(1, sent.GetProperty("future").GetArrayLength());
        Assert.True(SentRecord.IsCopyOf("timeline", record, sent.GetRawText()));
    }

    [Fact]
    public void A_record_with_something_else_in_the_list_is_still_held_back() =>
        Assert.Null(SentRecord.Of("timeline", Start + """ "text":"\ud800","photoIds":[null,5]}"""));

    private static object ReadByAnOlderApp(string kind, string sent) =>
        JsonSerializer.Deserialize(sent, RecordKinds.All.Single(k => k.Name == kind).Type, OlderApp)!;
}

using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Plant_field_names_follow_the_web_reader()
    {
        static JsonObject Row(int n, params (string Name, object? Value)[] fields)
        {
            var row = new JsonObject { ["id"] = Id(n) };
            foreach (var (name, value) in fields) row[name] = JsonSerializer.SerializeToNode(value, JsonSerializerOptions.Web);
            return row;
        }
        var plants = new[]
        {
            Row(1, ("nickname", "Earlier"), ("NickName", "Fern"), ("TAGS", new[] {"green"}),
                ("NOTES", "Test note"), ("favourite", false), ("FAVOURITE", true),
                ("COLLECTIONNUMBER", "F-7"), ("CoverPhotoId", Id(11)), ("ATTENTION", RowAttention()),
                ("WaterInOuterPot", true), ("deletedAt", Now), ("DeletedAt", null)),
            Row(2, ("NICKNAME", "Child"), ("ParentPlantId", Id(1))),
            Row(3, ("Nickname", "Away"), ("LivesElsewhere", true), ("LIVESWITH", "Friend")),
            Row(4, ("NICKNAME", "Deleted"), ("deletedAt", null), ("DeletedAt", Now)),
            Row(5, ("Nickname", "Previous"), ("nickname", "Last"), ("Nıckname", "Unknown extension"), ("Status", 3))
        };
        static JsonObject RowAttention() => new()
        {
            ["reason"] = "Earlier", ["Reason"] = "Dry edge", ["Since"] = "2026-03-04"
        };
        var photos = new[]
        {
            Row(10, ("SUBJECTID", Id(1)), ("TakenAt", Now), ("Description", "Newest")),
            Row(11, ("subjectId", Id(2)), ("SubjectId", Id(1)), ("takenAt", Now), ("TAKENAT", Now.AddDays(-1)),
                ("description", "Earlier"), ("Description", "Cover"), ("IsReference", true), ("isReference", false)),
            Row(12, ("SubjectId", Id(1)), ("IsReference", true)),
            Row(13, ("SubjectId", Id(1)), ("SubjectType", "Propagation")),
            Row(14, ("SubjectId", Id(1)), ("DeletedAt", Now)),
            Row(15, ("SubjectId", Id(1)), ("SubjectType", 0), ("TakenAt", Now.AddDays(-2)), ("deletedAt", Now), ("DeletedAt", null))
        };
        var collection = new { plants, photos };
        var plantsRead = Read<Plant[]>(Json(plants));
        var photosRead = Read<Photo[]>(Json(photos));
        var listed = new PlantFilter(Status: StatusFilter.All).Apply(plantsRead).Select(p => p.Id);
        var pages = plantsRead.Where(p => !p.IsDeleted).Select(p =>
        {
            var own = photosRead.Where(f => !f.IsDeleted && !f.IsReference && f.SubjectType == SubjectType.Plant && f.SubjectId == p.Id)
                .OrderByDescending(f => f.TakenAt).ToArray();
            return new
            {
                p.Id, p.Nickname, p.Notes, p.Tags, p.CollectionNumber, p.Favourite, p.LivesWith, p.Status,
                photos = own.Select(f => new { f.Id, f.Description, f.TakenAt }),
                cover = (own.FirstOrDefault(f => f.Id == p.CoverPhotoId) ?? own.FirstOrDefault())?.Id,
                reason = p.Attention?.Reason, since = p.Attention?.Since, form = WateringForms.Of(p),
                parent = p.ParentPlantId, children = plantsRead.Where(c => !c.IsDeleted && c.ParentPlantId == p.Id).Select(c => c.Id)
            };
        });
        Check("plant-field-names.json", "Synthetic records decoded with the web options on the plant list and page.",
            [new Case("Known plant and photo fields can have more than one spelling.", collection,
                new { listed, pages, deleted = plantsRead.Where(p => p.IsDeleted).Select(p => p.Id) })]);
    }
}

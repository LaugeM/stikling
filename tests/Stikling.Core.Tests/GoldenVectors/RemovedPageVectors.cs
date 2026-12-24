using Stikling.Core.People;
using Stikling.Core.Tidy;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Removed_page_groups_and_roles_match_the_web()
    {
        RemovedKind[] kinds = [RemovedKind.Note, RemovedKind.Plant, RemovedKind.Note, RemovedKind.Photo];
        var report = new RemovedReport(kinds.Select((k, i) =>
            new RemovedItem(k, Id(i + 1), Now.AddDays(-i), null, null, null, null)).ToList(), 2);
        var cases = new List<Case>();
        foreach (var role in Enum.GetValues<CollectionRole>())
        {
            var canEdit = new MemberAccess(Id(11), role, false, false).CanEdit;
            cases.Add(new Case($"Open as {role}", new { role, kinds },
                new { canEdit, groups = Enum.GetValues<RemovedKind>()
                    .Select(k => new { kind = k, ids = report.Of(k).Select(i => i.Id).ToArray() })
                    .Where(g => canEdit && g.ids.Length > 0).ToArray() }));
        }
        Check("recently-removed-page.json", "Compare the page's edit gate and the order within each nonempty group.", cases);
    }

    [Fact]
    public void Removed_subject_qualifiers_use_the_web_json_tokens()
    {
        var cases = new List<Case>();
        foreach (var token in new[] { "3", "\"3\"", "\"Unknown\"", "\"unknown\"", "null", "true", "{}", "[]", "\" 3 \"" })
        {
            var qualifier = System.Text.Json.JsonDocument.Parse(token).RootElement.Clone();
            var data = Json(new { id = Id(1), deletedAt = Now, nameQualifier = qualifier });
            var plant = Read<Stikling.Core.Models.Plant>(data);
            var cutting = Read<Stikling.Core.Models.Propagation>(data);
            var report = RemovedRules.Build([plant], [cutting], [], [], new HashSet<Guid>(), Now);
            cases.Add(new Case($"Read a removed subject with qualifier {token}", new { qualifier },
                new { plant = RemovedRules.IsFull(plant), cutting = RemovedRules.IsFull(cutting), report.Stripped }));
        }
        Check("recently-removed-qualifiers.json", "Read a removed subject's qualifier with the web converter.", cases);
    }
}

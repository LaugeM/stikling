using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void The_record_registry_and_backup_lists_match_the_shared_vector()
    {
        var data = new BackupData();
        var properties = JsonSerializerOptions.Web.GetTypeInfo(typeof(BackupData)).Properties;
        var kinds = RecordKinds.All.Select(kind => new { kind.Name, kind.Owner, kind.IsContent }).ToArray();
        var backupLists = BackupData.Lists.Select(list =>
        {
            // Find the wire name of the actual list, not a name guessed from its kind.
            var records = list.ListOrNull(data);
            Assert.NotNull(records);
            var property = properties.Single(p => p.Get is { } get && ReferenceEquals(get(data), records));
            return new { kind = list.Kind.Name, property = property.Name };
        }).ToArray();

        Check("record-kinds.json", "Record kinds in sync order and their backup lists in file order.",
            [new Case("registry", new { }, new { kinds, backupLists })]);
    }
}

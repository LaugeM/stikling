using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Api.Collections;
using Stikling.Api.Data;
using Stikling.Api.Sync;

namespace Stikling.Api.Tests;

[Collection(ApiCollection.People)]
public class FilteredIndexTests(ApiFactory api)
{
    private sealed record IndexRow(string Name, string Filter, string Keys);

    [Fact]
    public Task Sql_server_indexes_live_records_by_kind_and_people_where_known() => api.WithDbAsync(async db =>
    {
        var indexes = await db.Database.SqlQuery<IndexRow>($"""
            SELECT i.name AS Name, i.filter_definition AS Filter,
                STRING_AGG(c.name, ',') WITHIN GROUP (ORDER BY k.key_ordinal) AS [Keys]
            FROM sys.indexes i
            JOIN sys.index_columns k ON i.object_id = k.object_id AND i.index_id = k.index_id
            JOIN sys.columns c ON k.object_id = c.object_id AND k.column_id = c.column_id
            WHERE i.object_id IN (OBJECT_ID('Records'), OBJECT_ID('Invites'))
                AND i.has_filter = 1 AND i.is_disabled = 0 AND k.key_ordinal > 0
            GROUP BY i.name, i.filter_definition
            """).ToListAsync();

        Assert.Contains(new IndexRow("IX_Records_CollectionId_PlantId", "([Kind]=N'careLogs' AND [DeletedAt] IS NULL)", "CollectionId,PlantId"), indexes);
        Assert.Contains(new IndexRow("IX_Records_CollectionId_FromPropagationId", "([Kind]=N'plants' AND [DeletedAt] IS NULL)", "CollectionId,FromPropagationId"), indexes);
        Assert.Contains(new IndexRow("IX_Records_CollectionId_ParentPlantId", "([Kind]=N'propagations' AND [DeletedAt] IS NULL)", "CollectionId,ParentPlantId"), indexes);
        Assert.Contains(new IndexRow("IX_Records_CollectionId_CreatedBy", "([CreatedBy] IS NOT NULL)", "CollectionId,CreatedBy"), indexes);
        Assert.Contains(new IndexRow("IX_Invites_UsedBy", "([UsedBy] IS NOT NULL)", "UsedBy"), indexes);

        var columns = await db.Database.SqlQuery<string>($"""
            SELECT name AS Value FROM sys.computed_columns
            WHERE object_id = OBJECT_ID('Records') AND is_persisted = 1
                AND COLUMNPROPERTY(object_id, name, 'IsDeterministic') = 1
                AND name IN ('PlantId', 'FromPropagationId', 'ParentPlantId')
            """).ToListAsync();
        Assert.Equal(3, columns.Count);
    });

    [Fact]
    public Task An_escaped_plant_id_key_can_override_the_first_spelling() => api.WithDbAsync(async db =>
    {
        var collection = new Collection { Name = "Plants" };
        var first = Guid.NewGuid();
        var last = Guid.NewGuid();
        var id = Guid.NewGuid();
        // Store the escapes as written, since serializing the keys again would remove them.
        var log = new SyncedRecord
        {
            CollectionId = collection.Id, Kind = "careLogs", Id = id, Version = ++collection.LastVersion,
            Data = $$"""{"id":"{{id}}","plantId":"{{first}}","\u0070lantId":"{{last}}"}""",
        };
        db.Collections.Add(collection);
        db.Records.Add(log);
        await db.SaveChangesAsync();

        Assert.Null(log.PlantId);
        var records = new ServerRecords(db, collection, Guid.NewGuid(), TimeProvider.System, canWrite: false);
        Assert.Equal(id, Assert.Single(await records.CareLogs.GetForPlantAsync(last)).Id);
        Assert.Empty(await records.CareLogs.GetForPlantAsync(first));
    });

    [Fact]
    public Task Upgrading_finds_existing_links_and_keeps_the_original_json() => api.InEmptyDatabaseAsync(async db =>
    {
        await db.GetService<IMigrator>().MigrateAsync("AddMcpReceipts");
        var collection = new Collection { Name = "Plants" };
        db.Collections.Add(collection);
        var person = Guid.NewGuid();
        var other = Guid.NewGuid();
        Invite Invitation(Guid? usedBy) => new()
        {
            CollectionId = collection.Id, UsedBy = usedBy, TokenHash = Guid.NewGuid().ToString("N"), TokenCiphertext = [1],
        };
        var used = Invitation(person);
        db.Invites.AddRange(used, Invitation(null), Invitation(other));
        await db.SaveChangesAsync();

        var plant = Guid.NewGuid();
        var propagation = Guid.NewGuid();
        var care = Guid.NewGuid();
        var now = DateTimeOffset.UtcNow;
        var data = $$"""{"id":"{{care}}","plantId":"{{plant.ToString().ToUpperInvariant()}}"}""";
        var plantData = $$"""{"fromPropagationId":"{{propagation.ToString().ToUpperInvariant()}}"}""";
        var propagationData = $$"""{"parentPlantId":"{{plant.ToString().ToUpperInvariant()}}"}""";
        const string noSource = """{"fromPropagationId":null}""";
        const string badParent = """{"parentPlantId":"bad"}""";
        await db.Database.ExecuteSqlAsync($"""
            INSERT INTO Records (CollectionId, Kind, Id, Version, UpdatedAt, CreatedBy, Data) VALUES
            ({collection.Id}, 'careLogs', {care}, 1, {now}, {person}, {data}),
            ({collection.Id}, 'plants', {plant}, 2, {now}, {other}, {plantData}),
            ({collection.Id}, 'propagations', {propagation}, 3, {now}, NULL, {propagationData}),
            ({collection.Id}, 'plants', {Guid.NewGuid()}, 4, {now}, NULL, {noSource}),
            ({collection.Id}, 'propagations', {Guid.NewGuid()}, 5, {now}, NULL, {badParent})
            """);

        await DatabaseStartup.MigrateAsync(db, api.Services.GetRequiredService<InviteTokens>(), TimeProvider.System);

        var records = db.Records.AsNoTracking().Where(r => r.CollectionId == collection.Id);
        Assert.Equal(data, await records.Where(r => r.PlantId == plant).Select(r => r.Data).SingleAsync());
        Assert.Equal(plant, await records.Where(r => r.FromPropagationId == propagation).Select(r => r.Id).SingleAsync());
        Assert.Equal(propagation, await records.Where(r => r.ParentPlantId == plant).Select(r => r.Id).SingleAsync());
        Assert.Equal(2, await records.CountAsync(r => r.PlantId == null && r.FromPropagationId == null && r.ParentPlantId == null));
        Assert.Equal(care, await records.Where(r => r.CreatedBy == person).Select(r => r.Id).SingleAsync());
        Assert.Equal(used.Id, await db.Invites.Where(i => i.UsedBy == person).Select(i => i.Id).SingleAsync());

        await records.Where(r => r.CreatedBy == person).ExecuteUpdateAsync(set => set.SetProperty(r => r.CreatedBy, (Guid?)null));
        await db.Invites.Where(i => i.UsedBy == person).ExecuteUpdateAsync(set => set.SetProperty(i => i.UsedBy, (Guid?)null));
        Assert.Equal(other, await records.Where(r => r.CreatedBy != null).Select(r => r.CreatedBy).SingleAsync());
        Assert.Equal(other, await db.Invites.Where(i => i.UsedBy != null).Select(i => i.UsedBy).SingleAsync());

        await records.Where(r => r.Id == care).ExecuteUpdateAsync(set => set.SetProperty(r => r.Data, "{}"));
        Assert.Null(await records.Where(r => r.Id == care).Select(r => r.PlantId).SingleAsync());
    });
}

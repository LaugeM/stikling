using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.ChangeTracking;
using Stikling.Core.Sharing;

namespace Stikling.Api.Data;

public class StiklingDbContext(DbContextOptions<StiklingDbContext> options) : DbContext(options)
{
    public DbSet<Person> People => Set<Person>();
    public DbSet<Collection> Collections => Set<Collection>();
    public DbSet<Membership> Memberships => Set<Membership>();
    public DbSet<Invite> Invites => Set<Invite>();
    public DbSet<FormerMember> FormerMembers => Set<FormerMember>();
    public DbSet<SyncedRecord> Records => Set<SyncedRecord>();
    public DbSet<PersonSettings> PersonSettings => Set<PersonSettings>();
    public DbSet<PhotoImage> PhotoImages => Set<PhotoImage>();
    public DbSet<StoredFile> StoredFiles => Set<StoredFile>();
    public DbSet<DeletedAccount> DeletedAccounts => Set<DeletedAccount>();
    public DbSet<ShareLink> ShareLinks => Set<ShareLink>();
    public DbSet<PublicPage> PublicPages => Set<PublicPage>();
    public DbSet<FilteredPublicPage> FilteredPublicPages => Set<FilteredPublicPage>();
    public DbSet<PublicPageName> PublicPageNames => Set<PublicPageName>();
    public DbSet<StoredPushSubscription> PushSubscriptions => Set<StoredPushSubscription>();
    public DbSet<IdentificationUse> IdentificationUses => Set<IdentificationUse>();
    public DbSet<NotificationSchedule> NotificationSchedules => Set<NotificationSchedule>();

    public DbSet<CalendarFeed> CalendarFeeds => Set<CalendarFeed>();
    public DbSet<McpGrant> McpGrants => Set<McpGrant>();
    public DbSet<McpReceipt> McpReceipts => Set<McpReceipt>();

    /// <summary>
    /// Locks the collection's row until the end of the transaction, so changes to one collection
    /// take turns. Call it inside a transaction.
    /// </summary>
    public Task LockCollectionAsync(Guid collectionId) =>
        Collections
            .Where(c => c.Id == collectionId)
            .ExecuteUpdateAsync(set => set.SetProperty(c => c.LastVersion, c => c.LastVersion));

    /// <summary>
    /// Runs work that opens its own transaction, the way the retrying execution strategy needs it:
    /// when SQL Server drops the connection for a moment, the whole of it runs again from the start.
    /// So the work keeps everything it collects (lists of what to delete afterwards and so on) inside
    /// itself, and anything tracked from a failed try is forgotten before the next one. Queries and
    /// saves outside a transaction don't need this, but <c>ExecuteSqlAsync</c> does.
    /// </summary>
    public Task<T> RetryingAsync<T>(Func<Task<T>> work)
    {
        var first = true;
        return Database.CreateExecutionStrategy().ExecuteAsync(async () =>
        {
            if (!first)
                ChangeTracker.Clear();
            first = false;
            return await work();
        });
    }

    /// <inheritdoc cref="RetryingAsync{T}(Func{Task{T}})"/>
    public Task RetryingAsync(Func<Task> work) =>
        RetryingAsync(async () =>
        {
            await work();
            return true;
        });

    protected override void OnModelCreating(ModelBuilder model)
    {
        model.Entity<Person>(person =>
        {
            // Clerk's ids are case sensitive, and SQL Server compares text without case by default
            person.Property(p => p.ClerkUserId).HasMaxLength(100).UseCollation("Latin1_General_100_BIN2");
            person.HasIndex(p => p.ClerkUserId).IsUnique();
            person.Property(p => p.Name).HasMaxLength(Person.MaxNameLength);
        });

        model.Entity<Collection>(collection =>
        {
            collection.Property(c => c.Name).HasMaxLength(Collection.MaxNameLength);

            // Restrict, since a cascade from Person would give SQL Server more than one cascade path
            collection.HasOne<Person>().WithMany().HasForeignKey(c => c.OwnerPersonId).OnDelete(DeleteBehavior.Restrict);
        });

        model.Entity<Invite>(invite =>
        {
            invite.Property(i => i.TokenHash).HasColumnType("char(64)").IsFixedLength();
            invite.HasIndex(i => i.TokenHash).IsUnique();
            invite.Property(i => i.TokenCiphertext).HasMaxLength(64);
            invite.Property(i => i.Role).HasConversion<string>().HasMaxLength(20);
            invite.Property(i => i.ForName).HasMaxLength(60);
            invite.HasIndex(i => new { i.CreatedBy, i.CreatedAt });
            invite.HasIndex(i => i.UsedBy).HasFilter("[UsedBy] IS NOT NULL");
            invite.HasIndex(i => i.CollectionId);

            invite.HasOne<Collection>().WithMany().HasForeignKey(i => i.CollectionId).OnDelete(DeleteBehavior.Cascade);
            invite.HasOne<Person>().WithMany().HasForeignKey(i => i.CreatedBy).OnDelete(DeleteBehavior.SetNull);
        });

        model.Entity<FormerMember>(former =>
        {
            former.HasKey(f => new { f.CollectionId, f.PersonId });
            former.HasIndex(f => f.PersonId);
            former.HasOne<Collection>().WithMany().HasForeignKey(f => f.CollectionId).OnDelete(DeleteBehavior.Cascade);
            former.HasOne<Person>().WithMany().HasForeignKey(f => f.PersonId).OnDelete(DeleteBehavior.Cascade);
        });

        model.Entity<Membership>(membership =>
        {
            membership.HasKey(m => new { m.CollectionId, m.PersonId });
            membership.HasIndex(m => m.PersonId);
            membership.Property(m => m.Role).HasConversion<string>().HasMaxLength(20);
            membership.HasOne(m => m.Collection).WithMany(c => c.Members).HasForeignKey(m => m.CollectionId);
            membership.HasOne(m => m.Person).WithMany(p => p.Memberships).HasForeignKey(m => m.PersonId);
        });

        model.Entity<SyncedRecord>(record =>
        {
            // Ids are made on the devices, and a record the app creates on its own has the same
            // fixed id in every collection, so an id is only unique within its collection
            record.HasKey(r => new { r.CollectionId, r.Kind, r.Id });
            record.Property(r => r.Kind).HasMaxLength(30);
            record.HasIndex(r => new { r.CollectionId, r.Version }).IsUnique();
            record.HasIndex(r => new { r.CollectionId, r.CreatedBy }).HasFilter("[CreatedBy] IS NOT NULL");
            record.HasOne<Collection>().WithMany().HasForeignKey(r => r.CollectionId);

            // Photos, timeline entries and received histories point at their plant or propagation by
            // subjectId. Persisted, so the index is kept on writes and reading it never parses JSON.
            // TRY_CAST, so a record whose subjectId isn't an id gets null instead of failing the write.
            record.Property(r => r.SubjectId)
                .HasComputedColumnSql("TRY_CAST(JSON_VALUE([Data], '$.subjectId') AS uniqueidentifier)", stored: true);
            record.HasIndex(r => new { r.CollectionId, r.Kind, r.SubjectId });

            // SQL Server allows computed columns in the keys but only ordinary columns in the filters.
            // Include DeletedAt so the optimizer can use the IS NULL filters.
            // JSON_VALUE takes the first exact spelling. Leave ambiguous care logs for the case-insensitive
            // reader, which takes the last spelling, including keys with escaped ASCII letters.
            record.Property(r => r.PlantId).HasComputedColumnSql(
                "CASE WHEN [Kind] = N'careLogs' "
                + """AND [Data] COLLATE Latin1_General_100_CI_AS NOT LIKE N'%"plantId"%"plantId"%' """
                + @"AND [Data] NOT LIKE N'%\u00[4567]%' "
                + "THEN TRY_CAST(JSON_VALUE([Data], '$.plantId') AS uniqueidentifier) END", stored: true);
            record.HasIndex(r => new { r.CollectionId, r.PlantId })
                .HasFilter("[Kind] = N'careLogs' AND [DeletedAt] IS NULL").IncludeProperties(r => r.DeletedAt);

            record.Property(r => r.FromPropagationId).HasComputedColumnSql(
                "CASE WHEN [Kind] = N'plants' THEN TRY_CAST(JSON_VALUE([Data], '$.fromPropagationId') AS uniqueidentifier) END", stored: true);
            record.HasIndex(r => new { r.CollectionId, r.FromPropagationId })
                .HasFilter("[Kind] = N'plants' AND [DeletedAt] IS NULL").IncludeProperties(r => r.DeletedAt);

            record.Property(r => r.ParentPlantId).HasComputedColumnSql(
                "CASE WHEN [Kind] = N'propagations' THEN TRY_CAST(JSON_VALUE([Data], '$.parentPlantId') AS uniqueidentifier) END", stored: true);
            record.HasIndex(r => new { r.CollectionId, r.ParentPlantId })
                .HasFilter("[Kind] = N'propagations' AND [DeletedAt] IS NULL").IncludeProperties(r => r.DeletedAt);
        });

        model.Entity<PersonSettings>(settings =>
        {
            settings.HasKey(s => s.PersonId);
            settings.HasOne<Person>().WithOne().HasForeignKey<PersonSettings>(s => s.PersonId);
        });

        model.Entity<PhotoImage>(image =>
        {
            image.HasKey(i => new { i.CollectionId, i.PhotoId, i.Size });
            image.Property(i => i.Size).HasConversion<string>().HasMaxLength(20);
            image.Property(i => i.BlobName).HasMaxLength(200);
            image.HasOne<Collection>().WithMany().HasForeignKey(i => i.CollectionId);
        });

        model.Entity<StoredFile>(file =>
        {
            file.HasKey(f => new { f.CollectionId, f.FileId });
            file.Property(f => f.ContentType).HasMaxLength(50);
            file.Property(f => f.BlobName).HasMaxLength(200);
            file.HasOne<Collection>().WithMany().HasForeignKey(f => f.CollectionId);
        });

        model.Entity<ShareLink>(link =>
        {
            // The token is case sensitive
            link.Property(l => l.Token).HasMaxLength(40).UseCollation("Latin1_General_100_BIN2");
            link.HasIndex(l => l.Token).IsUnique();
            link.Property(l => l.SubjectType).HasConversion<string>().HasMaxLength(20);
            link.Property(l => l.Name).HasMaxLength(ShareLinkRules.MaxNameLength);
            link.Property(l => l.Line).HasMaxLength(ShareLinkRules.MaxLineLength);
            link.Property(l => l.TimeZone).HasMaxLength(100);
            link.Property(l => l.ShowNotes).HasDefaultValue(true);
            link.Property(l => l.LeftOutPhotoIds)
                .HasConversion(
                    ids => JsonSerializer.Serialize(ids, (JsonSerializerOptions?)null),
                    json => JsonSerializer.Deserialize<List<Guid>>(json, (JsonSerializerOptions?)null) ?? new List<Guid>(),
                    new ValueComparer<List<Guid>>(
                        (a, b) => a!.SequenceEqual(b!),
                        ids => ids.Aggregate(0, (hash, id) => HashCode.Combine(hash, id)),
                        ids => ids.ToList()));

            // A plant has at most one link that is on. Two devices asking at once get the same one.
            link.HasIndex(l => new { l.CollectionId, l.SubjectId }).IsUnique().HasFilter("[TurnedOffAt] IS NULL");
            link.HasIndex(l => new { l.CreatedBy, l.CreatedAt });

            link.HasOne<Collection>().WithMany().HasForeignKey(l => l.CollectionId).OnDelete(DeleteBehavior.Cascade);
            link.HasOne<Person>().WithMany().HasForeignKey(l => l.CreatedBy).OnDelete(DeleteBehavior.SetNull);
        });

        model.Entity<PublicPage>(page =>
        {
            // The token is case sensitive
            page.Property(p => p.Token).HasMaxLength(40).UseCollation("Latin1_General_100_BIN2");
            page.HasIndex(p => p.Token).IsUnique();
            page.Property(p => p.Name).HasMaxLength(PublicPageRules.MaxNameLength);
            page.Property(p => p.Title).HasMaxLength(PublicPageRules.MaxTitleLength);
            page.Property(p => p.Line).HasMaxLength(PublicPageRules.MaxLineLength);
            page.Property(p => p.Layout).HasConversion<string>().HasMaxLength(20).HasDefaultValue(PublicPageLayout.Shelves);
            page.Property(p => p.Order).HasConversion<string>().HasMaxLength(20).HasDefaultValue(PublicPageOrder.Newest);
            page.Property(p => p.ShowPropagations).HasDefaultValue(true);
            page.Property(p => p.Language).HasMaxLength(10);
            page.Property(p => p.SwapContact).HasMaxLength(PublicPageRules.MaxContactLength);
            page.Property(p => p.TimeZone).HasMaxLength(100);
            page.Property(p => p.NameClaims)
                .HasConversion(
                    claims => JsonSerializer.Serialize(claims, (JsonSerializerOptions?)null),
                    json => JsonSerializer.Deserialize<List<DateTimeOffset>>(json, (JsonSerializerOptions?)null) ?? new List<DateTimeOffset>(),
                    new ValueComparer<List<DateTimeOffset>>(
                        (a, b) => a!.SequenceEqual(b!),
                        claims => claims.Aggregate(0, (hash, claim) => HashCode.Combine(hash, claim)),
                        claims => claims.ToList()));

            // A name is used by one page at a time. Pages without one don't count.
            page.HasIndex(p => p.Name).IsUnique().HasFilter("[Name] IS NOT NULL");
            // A collection has one page that is on. Two devices asking at once get the same one.
            page.HasIndex(p => p.CollectionId).IsUnique().HasFilter("[TurnedOffAt] IS NULL");
            page.HasIndex(p => new { p.CreatedBy, p.CreatedAt });

            page.HasOne<Collection>().WithMany().HasForeignKey(p => p.CollectionId).OnDelete(DeleteBehavior.Cascade);
            page.HasOne<Person>().WithMany().HasForeignKey(p => p.CreatedBy).OnDelete(DeleteBehavior.SetNull);
        });

        model.Entity<FilteredPublicPage>(page =>
        {
            // The token is case sensitive
            page.Property(p => p.Token).HasMaxLength(40).UseCollation("Latin1_General_100_BIN2");
            page.HasIndex(p => p.Token).IsUnique();
            page.Property(p => p.FilterKind).HasConversion<string>().HasMaxLength(20);
            page.Property(p => p.FilterValue).HasMaxLength(PublicPageFilter.MaxValueLength);
            page.Property(p => p.Title).HasMaxLength(PublicPageRules.MaxTitleLength);
            page.Property(p => p.Line).HasMaxLength(PublicPageRules.MaxLineLength);
            page.Property(p => p.Layout).HasConversion<string>().HasMaxLength(20).HasDefaultValue(PublicPageLayout.Shelves);
            page.Property(p => p.Order).HasConversion<string>().HasMaxLength(20).HasDefaultValue(PublicPageOrder.Newest);
            page.Property(p => p.ShowPropagations).HasDefaultValue(true);
            page.Property(p => p.Language).HasMaxLength(10);
            page.Property(p => p.TimeZone).HasMaxLength(100);

            page.HasIndex(p => new { p.CollectionId, p.TurnedOffAt });
            page.HasIndex(p => new { p.CollectionId, p.FilterKind });
            page.HasIndex(p => new { p.CreatedBy, p.CreatedAt });

            page.HasOne<Collection>().WithMany().HasForeignKey(p => p.CollectionId).OnDelete(DeleteBehavior.Cascade);
            page.HasOne<Person>().WithMany().HasForeignKey(p => p.CreatedBy).OnDelete(DeleteBehavior.SetNull);
        });

        model.Entity<PublicPageName>(name =>
        {
            name.HasKey(n => n.NameHash);
            name.Property(n => n.NameHash).HasColumnType("char(64)").IsFixedLength();
        });

        model.Entity<StoredPushSubscription>(subscription =>
        {
            subscription.Property(s => s.Endpoint).HasMaxLength(StoredPushSubscription.MaxEndpointLength);
            subscription.Property(s => s.EndpointHash).HasMaxLength(64);
            subscription.Property(s => s.P256dh).HasMaxLength(200);
            subscription.Property(s => s.Auth).HasMaxLength(200);
            subscription.HasIndex(s => s.EndpointHash).IsUnique();
            subscription.HasIndex(s => s.PersonId);
            subscription.HasOne<Person>().WithMany().HasForeignKey(s => s.PersonId).OnDelete(DeleteBehavior.Cascade);
        });

        model.Entity<NotificationSchedule>(schedule =>
        {
            schedule.HasKey(s => s.PersonId);
            schedule.Property(s => s.TimeZone).HasMaxLength(100);
            schedule.HasIndex(s => s.NextSendAt);
            schedule.HasOne<Person>().WithOne().HasForeignKey<NotificationSchedule>(s => s.PersonId).OnDelete(DeleteBehavior.Cascade);
        });

        model.Entity<CalendarFeed>(feed =>
        {
            feed.HasKey(f => f.PersonId);
            feed.Property(f => f.TokenHash).HasColumnType("char(64)").IsFixedLength();
            feed.HasIndex(f => f.TokenHash).IsUnique();
            feed.HasOne<Person>().WithOne().HasForeignKey<CalendarFeed>(f => f.PersonId).OnDelete(DeleteBehavior.Cascade);
        });

        model.Entity<McpGrant>(grant =>
        {
            grant.HasKey(g => g.PersonId);
            grant.Property(g => g.TimeZone).HasMaxLength(64);
            grant.HasOne<Person>().WithOne().HasForeignKey<McpGrant>(g => g.PersonId).OnDelete(DeleteBehavior.Cascade);
            // No key to the collection: deleting an account deletes its collections before the person. A grant
            // on a collection that is gone, or that the person is no longer in, finds no rights and reads nothing
        });

        model.Entity<McpReceipt>(receipt =>
        {
            receipt.HasKey(r => r.Id);
            receipt.Property(r => r.Tool).HasMaxLength(McpReceipt.ToolLength);
            receipt.Property(r => r.RequestHash).HasMaxLength(McpReceipt.HashLength).IsUnicode(false);
            // A person's writes in the last minutes or today
            receipt.HasIndex(r => new { r.PersonId, r.CreatedAt });
            receipt.HasOne<Person>().WithMany().HasForeignKey(r => r.PersonId).OnDelete(DeleteBehavior.Cascade);
            // No key to the collection, for the same reason as on the grant
        });

        model.Entity<IdentificationUse>(use =>
        {
            use.HasKey(u => new { u.PersonId, u.Day });
            use.HasIndex(u => u.Day);
            use.HasOne<Person>().WithMany().HasForeignKey(u => u.PersonId).OnDelete(DeleteBehavior.Cascade);
        });

        model.Entity<DeletedAccount>(deleted =>
        {
            deleted.HasKey(d => d.ClerkUserId);
            deleted.Property(d => d.ClerkUserId).HasMaxLength(100).UseCollation("Latin1_General_100_BIN2");
        });
    }
}

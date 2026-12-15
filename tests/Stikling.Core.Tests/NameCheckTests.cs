using Stikling.Core.Models;
using Stikling.Core.Names;

namespace Stikling.Core.Tests;

public class NameCheckTests
{
    private static readonly DateOnly Today = new(2026, 11, 19);

    private static NameCheck Check(Guid plantId, DateOnly on, string? how = null) =>
        new() { PlantId = plantId, CheckedOn = on, How = how };

    [Theory]
    [InlineData(NameQualifier.Cf)]
    [InlineData(NameQualifier.Aff)]
    [InlineData(NameQualifier.Sp)]
    public void A_name_that_is_cf_aff_or_sp_can_be_checked(NameQualifier qualifier) =>
        Assert.True(NameChecks.NeedsChecking(qualifier));

    [Theory]
    [InlineData(null)]
    [InlineData(NameQualifier.Unknown)]
    public void A_sure_name_and_a_lost_one_are_never_checked(NameQualifier? qualifier) =>
        Assert.False(NameChecks.NeedsChecking(qualifier));

    [Theory]
    [InlineData(NameCheckHow.SellerTag)]
    [InlineData(" sellerTag ")]
    [InlineData("SELLERTAG")]
    public void A_way_of_checking_is_read_without_case_or_spaces(string how) =>
        Assert.Equal(NameCheckHow.SellerTag, NameCheckHow.Read(how));

    [Theory]
    [InlineData(NameCheckHow.SocietyList)]
    [InlineData(NameCheckHow.Key)]
    [InlineData(NameCheckHow.Person)]
    [InlineData(NameCheckHow.Other)]
    public void Every_way_of_checking_reads_as_itself(string how) =>
        Assert.Equal(how, NameCheckHow.Read(how));

    [Fact]
    public void A_way_this_version_doesnt_know_reads_as_other_and_is_kept_as_it_was()
    {
        var check = Check(Guid.NewGuid(), Today, "a note from a herbarium");

        Assert.Equal(NameCheckHow.Other, check.KnownHow);
        Assert.Equal("a note from a herbarium", check.How);
    }

    [Fact]
    public void A_check_with_no_way_said_has_none_to_read() =>
        Assert.Null(Check(Guid.NewGuid(), Today).KnownHow);

    [Fact]
    public void A_check_with_a_plant_a_day_and_a_way_is_fine() =>
        Assert.Empty(Check(Guid.NewGuid(), Today, NameCheckHow.Key).Validate(Today));

    [Fact]
    public void A_check_has_to_belong_to_a_plant()
    {
        var error = Assert.Single(Check(Guid.Empty, Today).Validate(Today));
        Assert.Equal("A name check needs a plant.", error);
    }

    [Fact]
    public void A_check_needs_a_day()
    {
        var error = Assert.Single(Check(Guid.NewGuid(), default).Validate(Today));
        Assert.Equal("A name check needs a day.", error);
    }

    [Fact]
    public void A_check_can_not_be_from_a_day_that_has_not_come()
    {
        var error = Assert.Single(Check(Guid.NewGuid(), Today.AddDays(1)).Validate(Today));
        Assert.Equal("That day hasn't come yet.", error);
    }

    [Fact]
    public void A_plants_checks_read_newest_first_and_leave_out_deleted_ones_and_other_plants()
    {
        var plant = Guid.NewGuid();
        var other = Guid.NewGuid();
        var old = Check(plant, new DateOnly(2024, 4, 1));
        var newest = Check(plant, new DateOnly(2026, 3, 1));
        var middle = Check(plant, new DateOnly(2025, 5, 1));
        var deleted = Check(plant, new DateOnly(2026, 6, 1));
        deleted.DeletedAt = DateTimeOffset.UnixEpoch;
        var elsewhere = Check(other, new DateOnly(2026, 7, 1));

        var checks = NameChecks.For([old, newest, deleted, middle, elsewhere], plant);

        Assert.Equal([newest.Id, middle.Id, old.Id], checks.Select(c => c.Id));
    }

    [Fact]
    public void Two_checks_on_the_same_day_put_the_one_made_last_first()
    {
        var plant = Guid.NewGuid();
        var first = Check(plant, Today);
        first.CreatedAt = new DateTimeOffset(2026, 11, 19, 8, 0, 0, TimeSpan.Zero);
        var second = Check(plant, Today);
        second.CreatedAt = new DateTimeOffset(2026, 11, 19, 9, 0, 0, TimeSpan.Zero);

        Assert.Equal([second.Id, first.Id], NameChecks.For([first, second], plant).Select(c => c.Id));
    }

    [Fact]
    public void Two_checks_made_at_the_same_moment_go_by_their_id_so_two_devices_agree()
    {
        var plant = Guid.NewGuid();
        var moment = new DateTimeOffset(2026, 11, 19, 8, 0, 0, TimeSpan.Zero);
        var lower = Check(plant, Today);
        lower.Id = Guid.Parse("00000000-0000-0000-0000-000000000001");
        var higher = Check(plant, Today);
        higher.Id = Guid.Parse("00000000-0000-0000-0000-000000000002");
        lower.CreatedAt = higher.CreatedAt = moment;

        Assert.Equal([higher.Id, lower.Id], NameChecks.For([lower, higher], plant).Select(c => c.Id));
    }
}

public class NameCheckServiceTests
{
    private static readonly DateOnly Today = new(2026, 11, 19);

    private readonly FakeNameCheckRepository checks = new();
    private readonly FakePlantRepository plants = new(stampsDates: true);
    private readonly FakePhotoRepository photos = new();

    private NameCheckService Service => new(checks, plants, photos, new FixedTime(new DateTimeOffset(2026, 11, 19, 12, 0, 0, TimeSpan.Zero)));

    private async Task<Plant> PlantAsync(NameQualifier? qualifier = NameQualifier.Cf)
    {
        var plant = new Plant { Genus = "Hoya", Species = "carnosa", NameQualifier = qualifier };
        await plants.SaveAsync(plant);
        return plant;
    }

    private async Task<Photo> PhotoAsync(Guid plantId, bool isReference = false, SubjectType subjectType = SubjectType.Plant)
    {
        var photo = new Photo
        {
            SubjectType = subjectType,
            SubjectId = plantId,
            TakenAt = new DateTimeOffset(2026, 11, 1, 10, 0, 0, TimeSpan.Zero),
            IsReference = isReference
        };
        await photos.AddAsync(photo);
        return photo;
    }

    [Fact]
    public async Task A_check_added_shows_on_its_plant_while_the_name_is_unsure()
    {
        var plant = await PlantAsync();

        await Service.AppendAsync(plant.Id, Today, NameCheckHow.SellerTag);

        var history = await Service.GetHistoryAsync(plant.Id);
        Assert.True(history.NeedsChecking);
        var check = Assert.Single(history.Checks);
        Assert.Same(check, history.Latest);
        Assert.Equal(NameCheckHow.SellerTag, check.KnownHow);
        Assert.Equal(Today, check.CheckedOn);
    }

    [Fact]
    public async Task A_second_check_adds_a_record_and_leaves_the_first_as_it_was()
    {
        var plant = await PlantAsync();
        var first = await Service.AppendAsync(plant.Id, new DateOnly(2026, 4, 1), NameCheckHow.Key);
        var firstUpdated = checks.Checks[first.Id].UpdatedAt;

        var second = await Service.AppendAsync(plant.Id, Today, NameCheckHow.Person);

        var history = await Service.GetHistoryAsync(plant.Id);
        Assert.Equal([second.Id, first.Id], history.Checks.Select(c => c.Id));
        Assert.NotEqual(first.Id, second.Id);
        Assert.Equal(2, checks.Checks.Count);
        Assert.Equal(NameCheckHow.Key, checks.Checks[first.Id].How);
        Assert.Equal(firstUpdated, checks.Checks[first.Id].UpdatedAt);
        Assert.Same(checks.Checks[second.Id], history.Latest);
    }

    [Fact]
    public async Task The_checks_stay_readable_after_the_name_becomes_sure()
    {
        var plant = await PlantAsync();
        var photo = await PhotoAsync(plant.Id);
        await Service.AppendAsync(plant.Id, new DateOnly(2026, 4, 1), NameCheckHow.SocietyList, photo.Id);

        plant.NameQualifier = null;
        await plants.SaveAsync(plant);

        var history = await Service.GetHistoryAsync(plant.Id);
        Assert.False(history.NeedsChecking);
        var check = Assert.Single(history.Checks);
        Assert.Equal(NameCheckHow.SocietyList, check.KnownHow);
        Assert.Equal(new DateOnly(2026, 4, 1), history.Latest!.CheckedOn);
    }

    [Fact]
    public async Task Adding_a_check_changes_nothing_on_the_plant()
    {
        var plant = await PlantAsync();
        var savesBefore = plants.Saves;

        await Service.AppendAsync(plant.Id, Today, NameCheckHow.Person);

        var stored = await plants.GetAsync(plant.Id);
        Assert.Equal(NameQualifier.Cf, stored!.NameQualifier);
        Assert.Equal("Hoya", stored.Genus);
        Assert.Equal("carnosa", stored.Species);
        Assert.Equal(savesBefore, plants.Saves);
    }

    [Fact]
    public async Task An_own_photo_of_the_same_plant_is_kept_as_the_evidence()
    {
        var plant = await PlantAsync();
        var photo = await PhotoAsync(plant.Id);

        var check = await Service.AppendAsync(plant.Id, Today, NameCheckHow.Key, photo.Id);

        Assert.Equal(photo.Id, check.PhotoId);
    }

    [Fact]
    public async Task Another_plants_photo_is_no_evidence_and_is_left_off()
    {
        var plant = await PlantAsync();
        var other = await PlantAsync();
        var theirs = await PhotoAsync(other.Id);

        var check = await Service.AppendAsync(plant.Id, Today, NameCheckHow.Key, theirs.Id);

        Assert.Null(check.PhotoId);
        Assert.Null(checks.Checks[check.Id].PhotoId);
    }

    [Fact]
    public async Task A_reference_photo_or_a_cuttings_photo_is_no_evidence_of_the_plant()
    {
        var plant = await PlantAsync();
        var reference = await PhotoAsync(plant.Id, isReference: true);
        var cutting = await PhotoAsync(plant.Id, subjectType: SubjectType.Propagation);

        Assert.Null((await Service.AppendAsync(plant.Id, Today, NameCheckHow.Key, reference.Id)).PhotoId);
        Assert.Null((await Service.AppendAsync(plant.Id, Today, NameCheckHow.Key, cutting.Id)).PhotoId);
    }

    [Fact]
    public async Task A_check_with_no_way_said_is_kept_as_other()
    {
        var plant = await PlantAsync();

        var check = await Service.AppendAsync(plant.Id, Today);

        Assert.Equal(NameCheckHow.Other, check.How);
    }

    [Fact]
    public async Task A_way_a_later_version_wrote_is_kept_as_other_when_a_check_is_added()
    {
        var plant = await PlantAsync();

        var check = await Service.AppendAsync(plant.Id, Today, "a herbarium sheet");

        Assert.Equal(NameCheckHow.Other, check.How);
    }

    [Theory]
    [InlineData(null)]
    [InlineData(NameQualifier.Unknown)]
    public async Task A_sure_or_lost_name_cannot_get_a_new_check(NameQualifier? qualifier)
    {
        var plant = await PlantAsync(qualifier);
        await Assert.ThrowsAsync<InvalidOperationException>(() => Service.AppendAsync(plant.Id, Today));
        Assert.Empty(checks.Checks);
    }

    [Fact]
    public async Task A_check_with_no_plant_is_not_saved()
    {
        await Assert.ThrowsAsync<InvalidOperationException>(() => Service.AppendAsync(Guid.NewGuid(), Today));

        Assert.Empty(checks.Checks);
    }

    [Fact]
    public async Task A_check_from_a_day_that_has_not_come_is_not_saved()
    {
        var plant = await PlantAsync();

        await Assert.ThrowsAsync<InvalidOperationException>(() => Service.AppendAsync(plant.Id, Today.AddDays(1)));

        Assert.Empty(checks.Checks);
    }

    [Fact]
    public async Task A_plant_that_never_checked_its_name_has_no_latest_check()
    {
        var plant = await PlantAsync(NameQualifier.Sp);

        var history = await Service.GetHistoryAsync(plant.Id);

        Assert.True(history.NeedsChecking);
        Assert.Empty(history.Checks);
        Assert.Null(history.Latest);
    }
}

using System.Text.Json;
using Stikling.Core.Edits;
using Stikling.Core.Models;

namespace Stikling.Core.Tests;

/// <summary>What a form does with its draft when the record behind it was changed or deleted meanwhile.</summary>
public class RecordEditTests
{
    private readonly Device<Plant> plants = new();

    private async Task<(Plant Draft, RecordEdit<Plant> Edit)> OpenAsync(Plant plant)
    {
        await plants.SaveAsync(plant);
        var draft = (await plants.GetAsync(plant.Id))!;
        return (draft, new RecordEdit<Plant>(draft));
    }

    private Task<EditOutcome> SaveAsync(RecordEdit<Plant> edit, Plant draft) => edit.SaveAsync(draft, plants);

    [Fact]
    public async Task With_nothing_changed_elsewhere_the_draft_itself_is_written()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before" });
        draft.Nickname = "Typed";

        var outcome = await SaveAsync(edit, draft);

        Assert.True(outcome.Saved);
        Assert.Same(draft, edit.Written);
        Assert.Null(draft.WritesOver);
        Assert.Equal("Typed", plants[draft].Nickname);
    }

    [Fact]
    public async Task Fields_changed_in_one_place_each_go_together()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", Notes = "Before", Medium = GrowingMedium.Soil });
        draft.Nickname = "Typed";
        plants.Elsewhere(draft, p => { p.Notes = "Newer"; p.Medium = GrowingMedium.Leca; });

        Assert.True((await SaveAsync(edit, draft)).Saved);

        Assert.Equal(("Typed", "Newer", GrowingMedium.Leca), (plants[draft].Nickname, plants[draft].Notes, plants[draft].Medium));
        // The form is still as the person left it, so what it shows doesn't change under them
        Assert.Equal("Before", draft.Notes);
    }

    [Theory]
    [InlineData(null, true)]
    [InlineData("", true)]
    [InlineData("Its own", false)]
    public async Task What_was_typed_goes_to_the_record_it_was_merged_into_and_asks_only_about_what_that_one_has(string? notes, bool saved)
    {
        var sellers = new Device<Seller>();
        var other = new Seller { Name = "The other one", Notes = notes };
        await sellers.SaveAsync(other);
        var draft = new Seller { Name = "Before", Notes = "Before" };
        await sellers.SaveAsync(draft);
        var edit = new RecordEdit<Seller>(draft);
        draft.Notes = "Typed";

        var outcome = await edit.SaveAsync(draft, _ => sellers.GetAsync(other.Id), (_, record) => sellers.SaveAsync(record), _ => []);

        Assert.Equal(saved, outcome.Saved);
        Assert.Equal(!saved, edit.IsAsking);
        Assert.Equal(("The other one", saved ? "Typed" : notes), (sellers[other].Name, sellers[other].Notes));
    }

    [Fact]
    public async Task A_field_cleared_elsewhere_stays_cleared()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", Notes = "Before" });
        draft.Nickname = "Typed";
        plants.Elsewhere(draft, p => p.Notes = null);

        await SaveAsync(edit, draft);

        Assert.Null(plants[draft].Notes);
    }

    [Fact]
    public async Task Fields_this_version_does_not_know_stay_as_the_newer_version_wrote_them()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", ExtensionData = new() { ["later"] = JsonSerializer.SerializeToElement(1) } });
        draft.Nickname = "Typed";
        plants.Elsewhere(draft, p => p.ExtensionData!["later"] = JsonSerializer.SerializeToElement(2));

        await SaveAsync(edit, draft);

        Assert.Equal(2, plants[draft].ExtensionData!["later"].GetInt32());
    }

    [Fact]
    public async Task The_same_change_in_both_places_is_not_a_conflict()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before" });
        draft.Nickname = "Same ";
        plants.Elsewhere(draft, p => p.Nickname = "Same");

        Assert.True((await SaveAsync(edit, draft)).Saved);
    }

    [Fact]
    public async Task An_empty_text_where_there_was_none_is_not_a_change()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before" });
        draft.Notes = "";
        plants.Elsewhere(draft, p => p.Notes = "Newer");

        Assert.True((await SaveAsync(edit, draft)).Saved);
        Assert.Equal("Newer", plants[draft].Notes);
    }

    [Fact]
    public async Task A_field_changed_in_both_places_is_asked_about_and_nothing_is_written()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before" });
        draft.Nickname = "Typed";
        plants.Elsewhere(draft, p => p.Nickname = "Newer");
        var writes = plants.Writes;

        var outcome = await SaveAsync(edit, draft);

        Assert.False(outcome.Saved);
        Assert.Empty(outcome.Errors);
        var conflict = Assert.Single(edit.Conflicts);
        Assert.Equal([nameof(Plant.Nickname)], conflict.Fields);
        Assert.Null(conflict.Choice);
        Assert.Equal(("Typed", "Newer"), (((Plant)edit.Mine!).Nickname, ((Plant)edit.Newer!).Nickname));
        Assert.Equal(writes, plants.Writes);
        Assert.Equal("Typed", draft.Nickname);
    }

    [Theory]
    [InlineData(EditChoice.Mine, "Typed")]
    [InlineData(EditChoice.Newer, "Newer")]
    public async Task The_choice_decides_and_the_rest_still_goes_together(EditChoice choice, string expected)
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", Notes = "Before", SitterNote = "Before" });
        draft.Nickname = "Typed";
        draft.SitterNote = "Typed too";
        plants.Elsewhere(draft, p => { p.Nickname = "Newer"; p.Notes = "Newer too"; });
        await SaveAsync(edit, draft);

        Assert.Single(edit.Conflicts).Choice = choice;
        Assert.True((await SaveAsync(edit, draft)).Saved);

        Assert.Equal((expected, "Newer too", "Typed too"), (plants[draft].Nickname, plants[draft].Notes, plants[draft].SitterNote));
        Assert.False(edit.IsAsking);
    }

    [Fact]
    public async Task A_choice_does_not_count_for_a_newer_value_that_was_not_shown()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before" });
        draft.Nickname = "Typed";
        plants.Elsewhere(draft, p => p.Nickname = "Newer");
        await SaveAsync(edit, draft);
        edit.Conflicts[0].Choice = EditChoice.Mine;
        plants.Elsewhere(draft, p => p.Nickname = "Newest");

        Assert.False((await SaveAsync(edit, draft)).Saved);

        Assert.Null(Assert.Single(edit.Conflicts).Choice);
        Assert.Equal("Newest", plants[draft].Nickname);
    }

    [Fact]
    public async Task Typing_again_after_picking_the_newer_one_is_asked_about_again()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before" });
        draft.Nickname = "Typed";
        plants.Elsewhere(draft, p => p.Nickname = "Newer");
        await SaveAsync(edit, draft);
        edit.Conflicts[0].Choice = EditChoice.Newer;
        draft.Nickname = "Typed again";

        Assert.False((await SaveAsync(edit, draft)).Saved);
        Assert.Equal("Typed again", draft.Nickname);
    }

    [Fact]
    public async Task Fields_that_belong_together_are_one_choice()
    {
        var (draft, edit) = await OpenAsync(new Plant { Genus = "Monstera", Species = "deliciosa" });
        draft.Species = "adansonii";
        plants.Elsewhere(draft, p => { p.Genus = "Philodendron"; p.Species = "hederaceum"; });
        await SaveAsync(edit, draft);

        var conflict = Assert.Single(edit.Conflicts);
        Assert.Equal([nameof(Plant.Genus), nameof(Plant.Species)], conflict.Fields);
        conflict.Choice = EditChoice.Mine;
        await SaveAsync(edit, draft);

        Assert.Equal(("Monstera", "adansonii"), (plants[draft].Genus, plants[draft].Species));
    }

    [Fact]
    public async Task Tags_added_and_taken_off_in_both_places_go_together()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", Tags = ["shelf", "old", "rare"] });
        draft.Tags = ["shelf", "rare", "mine"];
        plants.Elsewhere(draft, p => p.Tags = ["shelf", "old", "newer"]);

        Assert.True((await SaveAsync(edit, draft)).Saved);

        Assert.Equal(["shelf", "newer", "mine"], plants[draft].Tags);
    }

    [Fact]
    public async Task Own_fields_are_compared_one_by_one()
    {
        var (first, second, third) = (Guid.NewGuid(), Guid.NewGuid(), Guid.NewGuid());
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", OwnFields = { [first] = "a", [second] = "b" } });
        draft.OwnFields[first] = "typed";
        draft.OwnFields[third] = "typed";
        plants.Elsewhere(draft, p => { p.OwnFields.Remove(second); p.OwnFields[third] = "newer"; });

        await SaveAsync(edit, draft);
        var conflict = Assert.Single(edit.Conflicts);
        Assert.Equal(third.ToString(), conflict.Key);
        conflict.Choice = EditChoice.Newer;
        await SaveAsync(edit, draft);

        Assert.Equal(new Dictionary<Guid, string> { [first] = "typed", [third] = "newer" }, plants[draft].OwnFields);
    }

    [Fact]
    public async Task Marking_a_plant_with_nothing_more_to_say_is_still_a_change()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before" });
        draft.Spare = new SpareMark();
        plants.Elsewhere(draft, p => p.Notes = "Newer");

        await SaveAsync(edit, draft);

        Assert.NotNull(plants[draft].Spare);
    }

    [Fact]
    public async Task A_deleted_record_stays_deleted_until_it_is_brought_back()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", Notes = "Before" });
        draft.Nickname = "Typed";
        plants.Elsewhere(draft, p => { p.Notes = "Newer"; p.DeletedAt = p.UpdatedAt; });

        Assert.False((await SaveAsync(edit, draft)).Saved);
        Assert.True(edit.IsGone);
        Assert.True(plants[draft].IsDeleted);
        // Saving again asks again
        Assert.False((await SaveAsync(edit, draft)).Saved);
        Assert.Equal(2, edit.TimesAsked);
        var deletedAt = plants[draft].UpdatedAt;

        edit.BringBack();
        Assert.True((await SaveAsync(edit, draft)).Saved);

        Assert.False(plants[draft].IsDeleted);
        Assert.Equal(("Typed", "Newer"), (plants[draft].Nickname, plants[draft].Notes));
        Assert.True(plants[draft].UpdatedAt > deletedAt);
    }

    [Fact]
    public async Task Bringing_back_a_record_the_server_deleted_keeps_everything_the_form_had()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", Notes = "Before", Medium = GrowingMedium.Leca });
        draft.Nickname = "Typed";
        plants.StripElsewhere(draft);

        Assert.False((await SaveAsync(edit, draft)).Saved);
        edit.BringBack();
        Assert.True((await SaveAsync(edit, draft)).Saved);

        var stored = plants[draft];
        Assert.Equal(("Typed", "Before", GrowingMedium.Leca, false), (stored.Nickname, stored.Notes, stored.Medium, stored.IsDeleted));
    }

    [Fact]
    public async Task A_record_that_is_no_longer_stored_at_all_is_treated_as_deleted()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before" });
        plants.Forget(draft);

        Assert.False((await SaveAsync(edit, draft)).Saved);
        Assert.True(edit.IsGone);
        edit.BringBack();
        Assert.True((await SaveAsync(edit, draft)).Saved);
        Assert.Equal("Before", plants[draft].Nickname);
    }

    [Fact]
    public async Task A_change_between_the_read_and_the_write_is_put_together_too()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", Notes = "Before" });
        draft.Nickname = "Typed";
        plants.BeforeNextWrite = () => plants.Elsewhere(draft, p => p.Notes = "Just now");

        Assert.True((await SaveAsync(edit, draft)).Saved);

        Assert.Equal(("Typed", "Just now"), (plants[draft].Nickname, plants[draft].Notes));
    }

    [Fact]
    public async Task Saving_the_same_form_again_does_not_take_back_what_came_from_elsewhere()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", Notes = "Before" });
        draft.Nickname = "Typed";
        plants.Elsewhere(draft, p => { p.Notes = "Newer"; p.Nickname = "Newer"; });
        await SaveAsync(edit, draft);
        edit.Conflicts[0].Choice = EditChoice.Newer;
        await SaveAsync(edit, draft);

        draft.SitterNote = "Typed later";
        Assert.True((await SaveAsync(edit, draft)).Saved);

        Assert.Equal(("Newer", "Newer", "Typed later"), (plants[draft].Nickname, plants[draft].Notes, plants[draft].SitterNote));
    }

    [Fact]
    public async Task A_save_whose_later_step_failed_counts_as_saved()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before" });
        draft.Nickname = "Typed";

        await Assert.ThrowsAsync<PartlySavedException>(() => edit.SaveAsync(draft, plants.GetWithDeletedAsync, async (_, plant) =>
        {
            await plants.SaveAsync(plant);
            throw new PartlySavedException(new InvalidOperationException());
        }));
        plants.Elsewhere(draft, p => p.Nickname = "Newer");

        // Nothing was typed since the save, so the newer name stands
        Assert.True((await SaveAsync(edit, draft)).Saved);
        Assert.Equal("Newer", plants[draft].Nickname);
    }

    [Fact]
    public async Task What_changed_is_worked_out_from_the_stored_version()
    {
        var (draft, edit) = await OpenAsync(new Plant { Nickname = "Before", Medium = GrowingMedium.Soil });
        draft.Nickname = "Typed";
        plants.Elsewhere(draft, p => p.Medium = GrowingMedium.Leca);
        Plant? before = null;

        await edit.SaveAsync(draft, plants.GetWithDeletedAsync, (was, plant) =>
        {
            before = was;
            return plants.SaveAsync(plant);
        });

        Assert.Equal(("Before", GrowingMedium.Leca), (before!.Nickname, before.Medium));
    }

    [Fact]
    public async Task Changes_that_are_wrong_together_are_all_asked_about()
    {
        var store = new Device<Propagation>();
        var cutting = new Propagation { InitialCount = 5 };
        await store.SaveAsync(cutting);
        var draft = (await store.GetAsync(cutting.Id))!;
        var edit = new RecordEdit<Propagation>(draft);
        IReadOnlyList<string> Validate(Propagation p) => p.InitialCount < p.PottedUpCount ? ["Too few"] : [];
        draft.InitialCount = 3;
        store.Elsewhere(draft, p => p.PottedUpCount = 4);

        var outcome = await edit.SaveAsync(draft, store, Validate);

        Assert.False(outcome.Saved);
        var conflict = Assert.Single(edit.Conflicts);
        Assert.Equal([nameof(Propagation.PottedUpCount)], conflict.Fields);

        conflict.Choice = EditChoice.Newer;
        Assert.Equal(["Too few"], (await edit.SaveAsync(draft, store, Validate)).Errors);

        draft.InitialCount = 4;
        Assert.True((await edit.SaveAsync(draft, store, Validate)).Saved);
        Assert.Equal((4, 4), (store[draft].InitialCount, store[draft].PottedUpCount));
    }

    // Each pair would be a record nobody wrote if one half came from here and the other from elsewhere
    [Fact]
    public Task A_mix_keeps_its_amounts_with_the_unit_they_are_counted_in() => AssertOneQuestion(
        new SoilMix { Name = "Aroid", Unit = MixUnit.Parts, Ingredients = [new() { Name = "Bark", Amount = 2 }] },
        here => here.Unit = MixUnit.Percent,
        elsewhere => elsewhere.Ingredients = [new() { Name = "Bark", Amount = 3 }],
        nameof(SoilMix.Ingredients), nameof(SoilMix.Unit));

    [Fact]
    public Task Amounts_added_elsewhere_do_not_stay_on_a_mix_that_no_longer_counts_them() => AssertOneQuestion(
        new SoilMix { Name = "Aroid", Unit = MixUnit.Parts, Ingredients = [new() { Name = "Bark", Amount = 2 }] },
        here =>
        {
            here.Unit = MixUnit.None;
            here.Tidy();
        },
        elsewhere => elsewhere.Ingredients = [new() { Name = "Bark", Amount = 2 }, new() { Name = "Perlite", Amount = 1 }],
        nameof(SoilMix.Ingredients), nameof(SoilMix.Unit));

    [Fact]
    public Task A_recipe_keeps_its_ingredients_with_the_days_before_eating() => AssertOneQuestion(
        new TreatmentRecipe { Name = "Soap", Ingredients = [new() { Name = "Soap" }], DaysBeforeEating = 1 },
        here => here.DaysBeforeEating = 0,
        elsewhere => elsewhere.Ingredients = [new() { Name = "Something stronger" }],
        nameof(TreatmentRecipe.Ingredients), nameof(TreatmentRecipe.DaysBeforeEating));

    [Fact]
    public Task A_plan_keeps_its_steps_with_the_wait_before_the_next_round() => AssertOneQuestion(
        new TreatmentPlan { Name = "Mites", Steps = [new() { What = "Shower" }], RepeatAfterDays = 7 },
        here => here.RepeatAfterDays = 3,
        elsewhere => elsewhere.Steps = [new() { What = "Shower" }, new() { What = "Spray", DaysAfter = 5 }],
        nameof(TreatmentPlan.Steps), nameof(TreatmentPlan.RepeatAfterDays));

    [Fact]
    public Task A_plant_keeps_how_it_rests_with_when_it_grows() => AssertOneQuestion(
        new Plant { Nickname = "Tulip", GrowingSeason = GrowingSeason.Summer },
        here => here.RestHow = RestKind.Cooler,
        elsewhere => elsewhere.GrowingSeason = GrowingSeason.NoRest,
        nameof(Plant.GrowingSeason), nameof(Plant.RestHow));

    [Fact]
    public Task A_plant_keeps_its_soil_mix_with_the_soil() => AssertOneQuestion(
        new Plant { Nickname = "Hoya", Medium = GrowingMedium.Soil },
        here => here.SoilMixId = Guid.NewGuid(),
        elsewhere => elsewhere.Medium = GrowingMedium.Leca,
        nameof(Plant.Medium), nameof(Plant.SoilMixId));

    [Fact]
    public Task A_cutting_keeps_its_soil_mix_with_the_soil() => AssertOneQuestion(
        new Propagation { Nickname = "Hoya", Medium = GrowingMedium.Soil },
        here => here.SoilMixId = Guid.NewGuid(),
        elsewhere => elsewhere.Medium = GrowingMedium.Water,
        nameof(Propagation.Medium), nameof(Propagation.SoilMixId));

    [Fact]
    public Task What_came_up_stays_with_a_start_from_seed() => AssertOneQuestion(
        new Propagation { Nickname = "Hoya", Type = PropagationType.Seed, InitialCount = 5 },
        here => here.SeedsGerminated = 3,
        elsewhere => elsewhere.Type = PropagationType.Corm,
        nameof(Propagation.Type), nameof(Propagation.SeedsGerminated));

    private static async Task AssertOneQuestion<T>(T record, Action<T> here, Action<T> elsewhere, params string[] fields) where T : Entity
    {
        var store = new Device<T>();
        await store.SaveAsync(record);
        var draft = (await store.GetAsync(record.Id))!;
        var edit = new RecordEdit<T>(draft);
        here(draft);
        store.Elsewhere(draft, elsewhere);

        Assert.False((await edit.SaveAsync(draft, store)).Saved);

        Assert.Equal(fields.Order(), Assert.Single(edit.Conflicts).Fields.Order());
    }

    [Fact]
    public async Task Only_a_newer_value_that_can_solve_it_is_asked_about()
    {
        var store = new Device<Propagation>();
        var cutting = new Propagation { InitialCount = 5 };
        await store.SaveAsync(cutting);
        var draft = (await store.GetAsync(cutting.Id))!;
        var edit = new RecordEdit<Propagation>(draft);
        draft.InitialCount = 3;
        store.Elsewhere(draft, p => (p.PottedUpCount, p.SitterNote, p.Nickname) = (4, "Water on Sundays", "Corms"));

        await edit.SaveAsync(draft, store, p => p.InitialCount < p.PottedUpCount ? ["Too few"] : []);

        Assert.Equal([nameof(Propagation.PottedUpCount)], Assert.Single(edit.Conflicts).Fields);
    }

    /// <summary>A device's storage: what is saved is a copy, and <see cref="Elsewhere"/> is a sync that brings a newer one.</summary>
    private sealed class Device<T> : IRepository<T> where T : Entity
    {
        private readonly Dictionary<Guid, string> records = [];
        private DateTimeOffset clock = new(2026, 1, 1, 12, 0, 0, TimeSpan.Zero);

        public int Writes { get; private set; }

        public Action? BeforeNextWrite { get; set; }

        public T this[T record] => JsonSerializer.Deserialize<T>(records[record.Id])!;

        public void Elsewhere(T record, Action<T> change)
        {
            var stored = this[record];
            stored.UpdatedAt = clock = clock.AddSeconds(1);
            change(stored);
            records[record.Id] = JsonSerializer.Serialize(stored);
        }

        public void Forget(T record) => records.Remove(record.Id);

        public Task<IReadOnlyList<T>> GetAllAsync() => throw new NotSupportedException();

        public Task<T?> GetWithDeletedAsync(Guid id) =>
            Task.FromResult(records.TryGetValue(id, out var json) ? JsonSerializer.Deserialize<T>(json) : null);

        /// <summary>What sync leaves of a deletion on another device: the id and the dates.</summary>
        public void StripElsewhere(T item)
        {
            var deleted = clock = clock.AddSeconds(1);
            records[item.Id] = JsonSerializer.Serialize(new { item.Id, item.CreatedAt, UpdatedAt = deleted, DeletedAt = deleted });
        }

        public async Task<T?> GetAsync(Guid id) => await GetWithDeletedAsync(id) is { IsDeleted: false } record ? record : null;

        public Task SaveAsync(T item)
        {
            if (BeforeNextWrite is { } first)
            {
                BeforeNextWrite = null;
                first();
            }
            if (item.WritesOver is { } version && this[item].UpdatedAt != version)
                throw new RecordChangedException();
            item.UpdatedAt = clock = clock.AddSeconds(1);
            records[item.Id] = JsonSerializer.Serialize(item);
            Writes++;
            return Task.CompletedTask;
        }

        public Task DeleteAsync(Guid id) => throw new NotSupportedException();
    }
}

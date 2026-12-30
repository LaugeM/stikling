using System.Globalization;
using System.Text.Json.Nodes;
using Bunit;
using Microsoft.AspNetCore.Components;
using Stikling.Core.Feeds;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Products;
using Stikling.Core.Propagations;
using Stikling.Core.SoilMixes;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;
using Stikling.Core.Wishlist;
using FeedsPage = Stikling.Web.Pages.Feeds;
using PlantEditPage = Stikling.Web.Pages.PlantEdit;
using ProductsPage = Stikling.Web.Pages.Products;
using PropagationEditPage = Stikling.Web.Pages.PropagationEdit;
using SoilMixesPage = Stikling.Web.Pages.SoilMixes;
using TreatmentPlansPage = Stikling.Web.Pages.TreatmentPlans;
using TreatmentRecipesPage = Stikling.Web.Pages.TreatmentRecipes;
using WishEditPage = Stikling.Web.Pages.WishEdit;

namespace Stikling.Web.Tests;

/// <summary>
/// What every form that edits a stored record does when sync changes or deletes the record while it is open.
/// Each form is a class below that says how to open it, which field to type in and which other one to change.
/// </summary>
public abstract class KeepNewerFormTests<T> : KeepNewerTestSupport where T : Entity
{
    protected abstract RecordKind<T> Kind { get; }

    /// <summary>The field that is typed in, as it is stored.</summary>
    protected abstract string Mine { get; }

    /// <summary>A field that is on the form and isn't typed in.</summary>
    protected abstract string Other { get; }

    /// <summary>What <see cref="Other"/> holds when the form is opened.</summary>
    protected virtual string OtherBefore => "Before";

    /// <summary>What another device writes in it.</summary>
    protected virtual string OtherChanged => "From the other device";

    /// <summary>What <see cref="Mine"/> holds when the form is opened.</summary>
    protected virtual string MineBefore => "Before";

    /// <summary>What is typed in it.</summary>
    protected virtual string Typed => "Typed";

    /// <summary>What another device writes in it.</summary>
    protected virtual string MineChanged => "From the other device";

    // A number or a date is stored and shown in its own way
    protected virtual JsonNode MineChangedStored => MineChanged;

    protected virtual JsonNode OtherChangedStored => OtherChanged;

    protected virtual string Shown(string value) => value;

    /// <summary>Stores a record with the values from before in both fields and opens its form.</summary>
    protected abstract Task<(Guid Id, IRenderedComponent<IComponent> Page)> OpenFormAsync();

    protected abstract void Type(IRenderedComponent<IComponent> page, string text);

    /// <summary>The form is gone. The forms with a page of their own go to the list.</summary>
    protected virtual void AssertClosed(IRenderedComponent<IComponent> page) => Assert.Empty(page.FindAll(".newer-version"));

    protected void AssertAt(string path) => Assert.EndsWith("/" + path, Get<NavigationManager>().Uri);

    protected virtual void Save(IRenderedComponent<IComponent> page) => page.Find("form").Submit();

    [Fact]
    public async Task Saving_with_nothing_changed_elsewhere_writes_what_was_typed()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);

        Save(page);

        page.WaitForAssertion(() => Assert.Equal(Typed, Stored.Text(Kind, id, Mine)));
        Assert.Equal(OtherBefore, Stored.Text(Kind, id, Other));
        Assert.Empty(page.FindAll(".newer-version"));
    }

    [Fact]
    public async Task Another_field_changed_elsewhere_is_kept_beside_what_was_typed()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.ChangeElsewhere(Kind, id, Other, OtherChangedStored);
        Stored.ChangeElsewhere(Kind, id, "addedByANewerVersion", "kept");

        Save(page);

        page.WaitForAssertion(() => Assert.Equal(Typed, Stored.Text(Kind, id, Mine)));
        Assert.Equal(OtherChanged, Stored.Text(Kind, id, Other));
        Assert.Equal("kept", Stored.Text(Kind, id, "addedByANewerVersion"));
        Assert.Empty(page.FindAll(".newer-version"));
    }

    [Fact]
    public async Task The_same_field_changed_elsewhere_is_asked_about_and_my_choice_is_saved()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.ChangeElsewhere(Kind, id, Mine, MineChangedStored);

        Save(page);

        page.WaitForAssertion(() => Assert.NotNull(page.Find(".newer-version")));
        Assert.Equal(MineChanged, Stored.Text(Kind, id, Mine));
        var asked = page.Find(".newer-version").TextContent;
        Assert.Contains(Shown(Typed), asked);
        Assert.Contains(Shown(MineChanged), asked);

        // Nothing is picked for the person, so saving again asks again
        Save(page);
        Assert.Equal(MineChanged, Stored.Text(Kind, id, Mine));

        page.Find(".newer-version input[value=mine]").Change("mine");
        Save(page);

        page.WaitForAssertion(() => Assert.Equal(Typed, Stored.Text(Kind, id, Mine)));
    }

    [Fact]
    public async Task The_newer_version_can_be_kept_instead()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.ChangeElsewhere(Kind, id, Mine, MineChangedStored);
        Save(page);
        page.WaitForAssertion(() => Assert.NotNull(page.Find(".newer-version")));

        page.Find(".newer-version input[value=newer]").Change("newer");
        Save(page);

        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".newer-version")));
        Assert.Equal(MineChanged, Stored.Text(Kind, id, Mine));
    }

    [Fact]
    public virtual async Task A_record_deleted_elsewhere_stays_deleted_until_it_is_brought_back()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.DeleteElsewhere(Kind, id);

        Save(page);

        page.WaitForAssertion(() => Assert.NotNull(page.Find(".newer-version")));
        Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);

        page.Find(".newer-version .btn-outline-primary").Click();

        page.WaitForAssertion(() => Assert.Null(Stored.Record(Kind, id)["deletedAt"]));
        Assert.Equal(Typed, Stored.Text(Kind, id, Mine));
    }

    [Fact]
    public virtual async Task A_record_deleted_elsewhere_can_be_left_deleted()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.DeleteElsewhere(Kind, id);
        Save(page);
        page.WaitForAssertion(() => Assert.NotNull(page.Find(".newer-version")));

        page.Find(".newer-version .btn-link").Click();

        page.WaitForAssertion(() => AssertClosed(page));
        Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);
    }

    [Fact]
    public async Task A_change_that_lands_between_the_check_and_the_write_is_not_written_over()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.BeforeNextWrite = () => Stored.ChangeElsewhere(Kind, id, Other, OtherChangedStored);

        Save(page);

        page.WaitForAssertion(() => Assert.Equal(Typed, Stored.Text(Kind, id, Mine)));
        Assert.Equal(OtherChanged, Stored.Text(Kind, id, Other));
    }

    [Fact]
    public async Task A_save_that_never_gets_in_says_so_and_keeps_what_was_typed()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.BeforeEveryWrite = () => Stored.ChangeElsewhere(Kind, id, "addedByANewerVersion", "again");

        Save(page);

        page.WaitForAssertion(() => Assert.Contains("This was changed somewhere else while it was being saved", page.Find("[role=alert]").TextContent));
        Assert.Equal(MineBefore, Stored.Text(Kind, id, Mine));

        Stored.BeforeEveryWrite = null;
        Save(page);

        page.WaitForAssertion(() => Assert.Equal(Typed, Stored.Text(Kind, id, Mine)));
    }
}

/// <summary>A page whose form opens from Edit on a row of the list, and closes when it has saved.</summary>
public abstract class KeepNewerListFormTests<T, TPage> : KeepNewerFormTests<T> where T : Entity where TPage : IComponent
{
    protected abstract T Before { get; }

    protected override string Mine => "name";

    protected override string Other => "notes";

    protected abstract string NameId { get; }

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var record = await SeedAsync(Get<IRepository<T>>(), Before);
        var page = (IRenderedComponent<IComponent>)Open<TPage>();
        page.WaitForAssertion(() => Button(page, "Edit"));
        Button(page, "Edit").Click();
        page.WaitForAssertion(() => page.Find("#" + NameId));
        return (record.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#" + NameId).Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) => page.Find(".form-actions .btn-primary").Click();
}

public class KeepNewerProductTests : KeepNewerListFormTests<Product, ProductsPage>
{
    protected override RecordKind<Product> Kind => RecordKinds.Products;
    protected override Product Before => new() { Name = "Before", Notes = "Before" };
    protected override string NameId => "product-name";

    [Fact]
    public async Task Opening_and_saving_in_danish_keeps_every_decimal_of_a_nutrient_and_a_new_one_takes_a_comma()
    {
        var (culture, ui) = (CultureInfo.CurrentCulture, CultureInfo.CurrentUICulture);
        try
        {
            CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo("da");
            var product = await SeedAsync(Get<IRepository<Product>>(), new Product
            {
                Name = "Before", Nutrients = [new() { Nutrient = Nutrient.Nitrogen, Percent = 3.125m }]
            });
            var page = Open<ProductsPage>();
            page.WaitForAssertion(() => Button(page, "Rediger"));
            Button(page, "Rediger").Click();
            page.WaitForAssertion(() => Assert.Equal("3,125", page.Find("#product-Nitrogen").GetAttribute("value")));
            page.Find("#product-Potassium").Input("7,5");
            Type(page, "Typed");
            Save(page);

            page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(Kind, product.Id, Mine)));
            var saved = (await Get<IRepository<Product>>().GetAllAsync()).Single();
            Assert.Equal([(Nutrient.Nitrogen, 3.125m), (Nutrient.Potassium, 7.5m)], saved.Nutrients.Select(n => (n.Nutrient, n.Percent)));
        }
        finally
        {
            CultureInfo.CurrentCulture = culture;
            CultureInfo.CurrentUICulture = ui;
        }
    }
}

public class KeepNewerFeedTests : KeepNewerListFormTests<Feed, FeedsPage>
{
    protected override RecordKind<Feed> Kind => RecordKinds.Feeds;
    protected override Feed Before => new() { Name = "Before", Notes = "Before", Products = [new ProductDose { Name = "Grow", Amount = 2 }] };
    protected override string NameId => "feed-name";
}

public class KeepNewerSoilMixTests : KeepNewerListFormTests<SoilMix, SoilMixesPage>
{
    protected override RecordKind<SoilMix> Kind => RecordKinds.SoilMixes;
    protected override SoilMix Before => new() { Name = "Before", Notes = "Before", Ingredients = [new MixIngredient { Name = "Bark" }] };
    protected override string NameId => "mix-name";

    [Fact]
    public async Task A_mix_deleted_elsewhere_is_not_brought_back_by_saying_it_is_no_longer_mixed()
    {
        var mix = await SeedAsync(Get<IRepository<SoilMix>>(), Before);
        var page = Open<SoilMixesPage>();
        page.WaitForAssertion(() => Button(page, "No longer mixing it"));
        Stored.DeleteElsewhere(Kind, mix.Id);

        Button(page, "No longer mixing it").Click();

        page.WaitForAssertion(() => Assert.DoesNotContain("Bark", page.Markup));
        Assert.NotNull(Stored.Record(Kind, mix.Id)["deletedAt"]);
    }

    [Fact]
    public async Task Saying_a_mix_is_no_longer_mixed_keeps_what_was_changed_elsewhere()
    {
        var mix = await SeedAsync(Get<IRepository<SoilMix>>(), Before);
        var page = Open<SoilMixesPage>();
        page.WaitForAssertion(() => Button(page, "No longer mixing it"));
        Stored.ChangeElsewhere(Kind, mix.Id, "notes", "From the other device");

        Button(page, "No longer mixing it").Click();

        page.WaitForAssertion(() => Assert.NotNull(Stored.Record(Kind, mix.Id)["retiredOn"]));
        Assert.Equal("From the other device", Stored.Text(Kind, mix.Id, "notes"));
    }

    [Fact]
    public async Task Saying_a_mix_is_no_longer_mixed_says_so_when_it_never_gets_in()
    {
        var mix = await SeedAsync(Get<IRepository<SoilMix>>(), Before);
        var page = Open<SoilMixesPage>();
        page.WaitForAssertion(() => Button(page, "No longer mixing it"));
        Stored.BeforeEveryWrite = () => Stored.ChangeElsewhere(Kind, mix.Id, "notes", "again");

        Button(page, "No longer mixing it").Click();

        page.WaitForAssertion(() => Assert.NotEmpty(page.Find("[role=alert]").TextContent));
        Assert.Null(Stored.Record(Kind, mix.Id)["retiredOn"]);
    }

    [Fact]
    public async Task The_unit_and_the_amounts_are_one_question()
    {
        var mix = await SeedAsync(Get<IRepository<SoilMix>>(),
            new SoilMix { Name = "Before", Unit = MixUnit.Parts, Ingredients = [new MixIngredient { Name = "Bark", Amount = 2 }] });
        var page = Open<SoilMixesPage>();
        page.WaitForAssertion(() => Button(page, "Edit").Click());
        page.WaitForAssertion(() => page.Find("#mix-name"));
        Button(page, "Percent").Click();
        Stored.ChangeElsewhere(Kind, mix.Id, "ingredients", new JsonArray(new JsonObject { ["name"] = "Bark", ["amount"] = 3 }));

        Save(page);

        page.WaitForAssertion(() => Assert.Single(page.FindAll(".newer-version fieldset")));
        Assert.Contains("Bark 2%", page.Find(".newer-version").TextContent);
        Assert.Contains("3 × Bark", page.Find(".newer-version").TextContent);
        Assert.Equal("Parts", Stored.Text(Kind, mix.Id, "unit"));
    }
}

public class KeepNewerTreatmentRecipeTests : KeepNewerListFormTests<TreatmentRecipe, TreatmentRecipesPage>
{
    protected override RecordKind<TreatmentRecipe> Kind => RecordKinds.TreatmentRecipes;
    protected override TreatmentRecipe Before => new() { Name = "Before", Method = "Before", Ingredients = [new RecipeIngredient { Name = "Soap" }] };
    protected override string Other => "method";
    protected override string NameId => "recipe-name";
}

public class KeepNewerTreatmentPlanTests : KeepNewerListFormTests<TreatmentPlan, TreatmentPlansPage>
{
    protected override RecordKind<TreatmentPlan> Kind => RecordKinds.TreatmentPlans;
    protected override TreatmentPlan Before => new() { Name = "Before", Notes = "Before", Steps = [new PlanStep { What = "Shower" }] };
    protected override string NameId => "plan-name";
}

public class KeepNewerPlantTests : KeepNewerFormTests<Plant>
{
    protected override RecordKind<Plant> Kind => RecordKinds.Plants;
    protected override string Mine => "nickname";
    protected override string Other => "sitterNote";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Before", SitterNote = "Before" });
        var page = EditPlantForm(plant.Id);
        page.WaitForAssertion(() => page.Find("#nickname"));
        return (plant.Id, page);
    }

    protected override void AssertClosed(IRenderedComponent<IComponent> page) => AssertAt("plants");

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#nickname").Change(text);

    [Fact]
    public async Task The_history_only_gets_what_this_form_changed()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Typed");
        Stored.ChangeElsewhere(Kind, id, "medium", "Leca");

        Save(page);

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(Kind, id, Mine)));
        Assert.Equal("Leca", Stored.Text(Kind, id, "medium"));
        Assert.DoesNotContain(Stored.All(RecordKinds.Timeline), entry => entry.ToJsonString().Contains("Medium", StringComparison.OrdinalIgnoreCase));
    }
}

public class KeepNewerPropagationTests : KeepNewerFormTests<Propagation>
{
    protected override RecordKind<Propagation> Kind => RecordKinds.Propagations;
    protected override string Mine => "nickname";
    protected override string Other => "sitterNote";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var cutting = await SeedAsync(Get<IPropagationRepository>(),
            new Propagation { Nickname = "Before", SitterNote = "Before", StartedOn = Today.AddDays(-10) });
        var page = Render<PropagationEditPage>(p => p.Add(x => x.Id, cutting.Id));
        page.WaitForAssertion(() => page.Find("#nickname"));
        return (cutting.Id, page);
    }

    protected override void AssertClosed(IRenderedComponent<IComponent> page) => AssertAt("propagations");

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#nickname").Change(text);

    [Fact]
    public async Task A_newer_count_that_does_not_fit_is_asked_about_with_the_reason()
    {
        var cutting = await SeedAsync(Get<IPropagationRepository>(), new Propagation { Nickname = "Before", InitialCount = 5, StartedOn = Today.AddDays(-10) });
        var page = Render<PropagationEditPage>(p => p.Add(x => x.Id, cutting.Id));
        page.WaitForAssertion(() => page.Find("#nickname"));
        page.Find("#count").Change("3");
        Stored.ChangeElsewhere(Kind, cutting.Id, "failedCount", 4);
        Stored.ChangeElsewhere(Kind, cutting.Id, "sitterNote", "From the other device");

        Save(page);

        page.WaitForAssertion(() => Assert.Single(page.FindAll(".newer-version fieldset")));
        var asked = page.Find(".newer-version").TextContent;
        Assert.Contains("doesn't fit with something that was changed somewhere else", asked);
        Assert.NotEmpty(page.FindAll(".newer-version li"));
        Assert.Contains("As it was when you opened it", asked);
        Assert.DoesNotContain("What you typed", page.Find(".newer-version fieldset").TextContent);
    }

    [Fact]
    public async Task Saving_with_a_choice_missing_says_where()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Typed");
        page.Find("#sitter-note").Change("Typed");
        Stored.ChangeElsewhere(Kind, id, "nickname", "From the other device");
        Stored.ChangeElsewhere(Kind, id, "sitterNote", "From the other device");
        Save(page);
        page.WaitForAssertion(() => Assert.Equal(2, page.FindAll(".newer-version fieldset").Count));
        Assert.DoesNotContain("You haven't chosen here yet", page.Markup);
        page.Find(".newer-version input[value=mine]").Change("mine");

        Save(page);

        page.WaitForAssertion(() => Assert.Contains("You haven't chosen here yet", page.Markup));
        var fieldsets = page.FindAll(".newer-version fieldset");
        Assert.DoesNotContain("You haven't chosen here yet", fieldsets[0].TextContent);
        Assert.Contains("You haven't chosen here yet", fieldsets[1].TextContent);
        Assert.Equal(page.Find(".newer-missing").Id, fieldsets[1].GetAttribute("aria-describedby"));

        page.FindAll(".newer-version input[value=newer]")[1].Change("newer");
        Assert.DoesNotContain("You haven't chosen here yet", page.Markup);
    }

    [Fact]
    public async Task A_room_that_was_only_typed_has_its_name_in_the_question()
    {
        var (id, page) = await OpenFormAsync();
        page.Find(".room-chip.new").Click();
        page.Find(".room-picker input").Input("Kitchen");
        Stored.ChangeElsewhere(Kind, id, "placeId", Guid.NewGuid().ToString());

        Save(page);

        page.WaitForAssertion(() => Assert.Contains("Kitchen", page.Find(".newer-version fieldset").TextContent));
    }
}

public class KeepNewerWishTests : KeepNewerFormTests<Wish>
{
    protected override RecordKind<Wish> Kind => RecordKinds.Wishes;
    protected override string Mine => "name";
    protected override string Other => "notes";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var wish = await SeedAsync(Get<IWishRepository>(), new Wish { Name = "Before", Notes = "Before" });
        var page = Render<WishEditPage>(p => p.Add(x => x.Id, wish.Id));
        page.WaitForAssertion(() => page.Find("#wish-name"));
        return (wish.Id, page);
    }

    protected override void AssertClosed(IRenderedComponent<IComponent> page) => AssertAt("wishlist");

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#wish-name").Change(text);
}

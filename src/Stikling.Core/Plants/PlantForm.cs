using Stikling.Core.Edits;
using Stikling.Core.Fields;
using Stikling.Core.Models;
using Stikling.Core.SoilMixes;
using Stikling.Core.Names;
using Stikling.Core.Pests;
using Stikling.Core.Pots;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Plants;

/// <summary>What saving the add or edit form came to.</summary>
/// <param name="Errors">What is wrong with the form. Empty means it was saved, and nothing was written otherwise.</param>
/// <param name="Created">This save created the plant, so the photos taken for it belong to it now.</param>
/// <param name="LikesOffer">Other plants of the same species that lack the needs just set.</param>
/// <param name="LikesFields">Which needs the offer is about.</param>
/// <param name="LaterError">A step after the plant was saved failed, like moving the wish to Got or a line in its history. Logged, not a failed save.</param>
public sealed record PlantFormResult(
    IReadOnlyList<string> Errors,
    bool Created,
    IReadOnlyList<Plant> LikesOffer,
    IReadOnlyList<LikesField> LikesFields,
    Exception? LaterError)
{
    /// <summary>The form was wrong, so nothing was written.</summary>
    public PlantFormResult(IReadOnlyList<string> errors) : this(errors, false, [], [], null)
    {
    }

    /// <summary>The plant was changed or deleted elsewhere, and <see cref="PlantForm.Edit"/> asks what to do. Nothing was written.</summary>
    public bool NeedsAnswer { get; init; }
}

/// <summary>
/// The rules of filling in and saving a plant on the add and edit form, kept apart from the page so
/// they can be tested. The page binds to <see cref="Plant"/> and calls the methods here. A form that
/// failed part of the way can be saved again: what already ran isn't done twice.
/// </summary>
public sealed class PlantForm
{
    private readonly PlantForms deps;
    private readonly Func<Enum, string> label;
    private readonly Dictionary<Guid, string?> fieldInputs = [];
    private readonly List<Pot> pots;
    private List<OwnField> ownFields;
    private Plant? startedWith;
    private readonly PlantDictionary? dictionary;
    private string? sellerTextStart;
    private readonly (string? Text, Guid? Written, Guid? PlaceId) locationStart;
    private bool quarantineTouched;
    private readonly Guid? goneFeed;
    private (Guid Typed, SellerChoice Stored)? storedSeller;

    // A seller or place there is none of yet. It is stored with the plant, so a form that is left leaves nothing behind
    private SellerChoice? seller;
    private PlaceChoice? place;
    private bool mediumPicked;

    // What a save has done, so saving again after a failure carries on instead of starting over
    private bool written;
    private bool cameInsideAtSave;
    private bool startMoveAtSave;
    private Plant? likesBefore;
    private bool transitionStarted;
    private bool checkSaved;

    internal PlantForm(
        PlantForms deps,
        PlantFormData data,
        Func<Enum, string> label,
        Plant plant,
        Plant? original,
        bool fromWish,
        LooseDate? copiedDate,
        string? copiedFrom,
        Wish? wish)
    {
        this.deps = deps;
        this.label = label;
        Plant = plant;
        Original = original;
        IsNew = original is null;
        Stored = !IsNew;
        CopiedDate = copiedDate;
        CopiedFrom = copiedFrom;
        Wish = wish;
        plantList = [.. data.Plants];
        Propagations = data.Propagations;
        Places = data.Places;
        pots = [.. data.Pots];
        Mixes = data.Mixes;
        Batches = data.Batches;
        Feeds = data.Feeds;
        SellerList = data.Sellers;
        Settings = data.Settings;
        ownFields = [.. data.OwnFields];
        wishes = data.Wishes;
        dictionary = data.Dictionary;

        Location = data.Places.NameOf(plant.PlaceId);
        locationStart = (Location, plant.PlaceId, data.Places.Find(plant.PlaceId)?.Id);

        // A feed deleted since it was picked reads as off, so saving the plant clears it the same way
        if (plant.WateringFeedId is { } feedId && !Feeds.Any(f => f.Id == feedId))
        {
            goneFeed = feedId;
            SetWateringFeed(null);
        }

        SellerText = data.Sellers.For(plant.SellerId, plant.Source)?.Name ?? plant.Source;
        // A wish's "found at" is made into a seller on save, like anything typed
        sellerTextStart = fromWish ? null : SellerText;

        foreach (var field in ownFields)
            fieldInputs[field.Id] = ForEditing(field, plant.OwnFields.GetValueOrDefault(field.Id));

        if (!IsNew)
            Edit = StartEdit();
    }

    private RecordEdit<Plant> StartEdit() => new(Plant, plant =>
    {
        PlantService.Tidy(plant);
        // A place that was merged into another reads as that one, and one that isn't here any more as none
        if (plant.PlaceId == locationStart.Written)
            plant.PlaceId = locationStart.PlaceId;
        // Saving links a seller that is only written in Source, here and on every other device
        if (plant.SellerId is null && SellerList.For(null, plant.Source) is { } known)
            (plant.SellerId, plant.Source) = (known.Id, known.Name);
        // Only the one that was gone when the form was opened. Another device can have picked one that is new since
        if (goneFeed is not null && plant.WateringFeedId == goneFeed)
            (plant.WateringFeedId, plant.WateringFeedEvery) = (null, null);
    });

    private readonly IReadOnlyList<Wish> wishes;

    // A new plant as the form started, e.g. a duplicate, to tell what was set here
    internal void RememberStart() => startedWith = Plant.Copy();

    private DateOnly Today => deps.Time.Today();

    /// <summary>The draft the page binds to.</summary>
    public Plant Plant { get; }

    /// <summary>The plant as it was stored, to record what changed. Null while it is new.</summary>
    public Plant? Original { get; private set; }

    /// <summary>What to ask when the plant was changed or deleted elsewhere while the form was open. Null while it is new.</summary>
    public RecordEdit<Plant>? Edit { get; private set; }

    /// <summary>True until the plant has been created. A form that failed after creating it saves as an edit.</summary>
    public bool IsNew { get; private set; }

    /// <summary>
    /// The plant is stored, even when the create that stored it failed partway and <see cref="IsNew"/> is
    /// still true. The photos taken for it belong to it then, so leaving the page keeps them.
    /// </summary>
    public bool Stored { get; private set; }

    /// <summary>When the plant this one is copied from was got, to offer the same date.</summary>
    public LooseDate? CopiedDate { get; }

    public string? CopiedFrom { get; }

    /// <summary>The wish the form was started from, if any.</summary>
    public Wish? Wish { get; }

    public bool MarkWishGot { get; set; } = true;

    /// <summary>The wish this plant is for: the one it was started from, else an open wish with the same names.</summary>
    public Wish? WishHere =>
        !IsNew ? null
        : Wish is { IsGot: false } chosen ? chosen
        : WishMatches.OpenFor(Plant.Genus, Plant.Species, Plant.Cultivar, Plant.Nickname, wishes, dictionary).FirstOrDefault();

    /// <summary>What the Where from box says. A seller is only looked up again when it was changed.</summary>
    public string? SellerText { get; set; }

    /// <summary>As picked, "Living room / Windowsill". A room is made from it when saving.</summary>
    public string? Location { get; set; }

    public IReadOnlyList<Plant> Plants => plantList;

    private readonly List<Plant> plantList;

    /// <summary>
    /// Makes a plant saved while the form is open, like a parent that lives with someone else,
    /// known to the form so the parent picker can list it.
    /// </summary>
    public void AddKnownPlant(Plant plant)
    {
        if (plantList.All(p => p.Id != plant.Id))
            plantList.Add(plant);
    }

    public IReadOnlyList<Propagation> Propagations { get; }

    public Places Places { get; }

    public IReadOnlyList<Pot> Pots => pots;

    public IReadOnlyList<SoilMix> Mixes { get; }

    /// <summary>The batches of soil, for picking one beside the mix.</summary>
    public IReadOnlyList<BatchOption> Batches { get; }

    /// <summary>The feeds by name.</summary>
    public IReadOnlyList<Feed> Feeds { get; }

    public SellerList SellerList { get; }

    public IReadOnlyList<OwnField> OwnFields => ownFields;

    public UserSettings Settings { get; }

    public void AddPot(Pot pot) => pots.Add(pot);

    /// <summary>Takes a field just added into the form with an empty input, leaving the other inputs alone.</summary>
    public async Task AddOwnFieldAsync(OwnField field)
    {
        ownFields = [.. await deps.OwnFieldBook.GetAllAsync()];
        fieldInputs.TryAdd(field.Id, null);
    }

    // Change only the separator of a stored number, not its precision or an older non-number.
    private static string? ForEditing(OwnField field, string? value) =>
        field.Kind == OwnFieldKind.Number && value is not null && Stikling.Core.Text.TypedNumber.TryRead(value, out _)
            ? value.Replace(".", System.Globalization.CultureInfo.CurrentCulture.NumberFormat.NumberDecimalSeparator)
            : value;

    public string? FieldInput(Guid fieldId) => fieldInputs.GetValueOrDefault(fieldId);

    public void SetFieldInput(Guid fieldId, string? value) => fieldInputs[fieldId] = value;

    /// <summary>
    /// How much wider the inner pot picked now is than the one saved, for a note under the picker.
    /// Null for a new plant, when the pot hasn't changed or when a width is missing.
    /// </summary>
    public PotSizeChange? InnerPotChange =>
        Original?.InnerPotId is { } was && Plant.InnerPotId is { } now && was != now
            ? PotSizeChange.Between(pots.FirstOrDefault(p => p.Id == was), pots.FirstOrDefault(p => p.Id == now),
                PotSizeChange.WarnLimit(Settings))
            : null;

    public string? PotName(Guid id) => pots.FirstOrDefault(p => p.Id == id)?.StoredName;

    public string? MixName(Guid id) => Mixes.FirstOrDefault(m => m.Id == id)?.Name;

    public string? FeedName(Guid id) => Feeds.FirstOrDefault(f => f.Id == id)?.Name;

    public Pot? FindPot(Guid id) => pots.FirstOrDefault(p => p.Id == id);

    /// <summary>The feed given with the water, or null when it is off or the feed is gone.</summary>
    public Guid? FeedChoice => Plant.WateringFeedId is { } id && Feeds.Any(f => f.Id == id) ? id : null;

    public void SetWateringFeed(Guid? id)
    {
        if (id is { } feed)
        {
            Plant.WateringFeedId = feed;
            Plant.WateringFeedEvery ??= 1;
        }
        else
        {
            Plant.WateringFeedId = null;
            Plant.WateringFeedEvery = null;
        }
    }

    /// <summary>Sets the weight of the pot when dry. The day it was weighed is today from then on, and none when both weights are empty.</summary>
    public void SetDryWeight(int? grams)
    {
        if (Plant.DryWeightGrams == grams)
            return;
        Plant.DryWeightGrams = grams;
        WeightsChanged();
    }

    /// <summary>Sets the weight of the pot just after watering, the same way as <see cref="SetDryWeight"/>.</summary>
    public void SetWateredWeight(int? grams)
    {
        if (Plant.WateredWeightGrams == grams)
            return;
        Plant.WateredWeightGrams = grams;
        WeightsChanged();
    }

    private void WeightsChanged() =>
        Plant.WeighedOn = Plant.DryWeightGrams is null && Plant.WateredWeightGrams is null ? null : Today;

    /// <summary>The setting for how long a plant is kept apart.</summary>
    public int QuarantineLength => Settings.QuarantineDays ?? Plant.DefaultQuarantineDays;

    /// <summary>
    /// A new plant starts in quarantine if it was bought, swapped or gifted, until the person has
    /// ticked or unticked the box themselves. The page calls this when the origin changes.
    /// </summary>
    public void OriginChanged()
    {
        if (!IsNew || !Settings.QuarantineNewPlants || quarantineTouched)
            return;

        var on = PlantService.StartsInQuarantine(Plant.Origin, true);
        Plant.QuarantinedSince = on ? Today : null;
        Plant.QuarantineDays = on ? QuarantineLength : null;
    }

    /// <summary>Ticking it again after unticking keeps the date it had, so a slip doesn't restart the count.</summary>
    public void SetQuarantine(bool on)
    {
        quarantineTouched = true;
        Plant.QuarantinedSince = on ? Original?.QuarantinedSince ?? Today : null;
        Plant.QuarantineDays = on ? Original?.QuarantineDays ?? QuarantineLength : null;
    }

    /// <summary>Back from outside: a saved plant's place was changed from an outdoor one to an indoor one.</summary>
    public bool CameInside
    {
        get
        {
            if (IsNew || Original is null || Original.InQuarantine || string.IsNullOrWhiteSpace(Location))
                return false;
            if (!Places.IsOutdoors(Original.PlaceId))
                return false;

            // A place that doesn't exist yet is indoors, unless it's a new spot in an outdoor room
            if (Places.Named(Location) is { } place)
                return !Places.IsOutdoors(place.Id);
            return Places.RoomNamed(RoomName.Split(Location).Item1)?.Outdoors != true;
        }
    }

    public bool BackQuarantine { get; set; }

    public bool BackChecked { get; set; }

    /// <summary>Soil or water into LECA or PON on a saved plant that isn't already being tracked.</summary>
    public bool OffersTransition =>
        !IsNew && Original is not null && Plant.InCollection && !Plant.InTransition
        && PlantService.OffersTransition(Original.Medium, Plant.Medium);

    public bool TrackTransition { get; set; } = true;

    // A pot that suggests a medium sets it on a new plant, until the person has picked a medium
    // themselves. A saved plant's medium was already chosen, so a pot never changes it
    private bool MediumChosen => !IsNew || mediumPicked;

    public void SetMedium(GrowingMedium medium)
    {
        var offered = OffersTransition;
        Plant.Medium = medium;
        mediumPicked = true;
        if (!offered)
            TrackTransition = true;
    }

    public void SetInnerPot(Guid? id)
    {
        var offered = OffersTransition;
        Plant.InnerPotId = id;
        Plant.Medium = PotKinds.MediumAfterPicking(pots.FirstOrDefault(p => p.Id == id), Plant.Medium, MediumChosen);
        if (!offered)
            TrackTransition = true;
    }

    /// <summary>Clearing the outer pot clears what would be kept in it.</summary>
    public void SetOuterPot(Guid? id)
    {
        Plant.OuterPotId = id;
        if (id is null)
        {
            Plant.WaterInOuterPot = false;
            Plant.OuterPotWatering = null;
        }
    }

    /// <summary>
    /// Checks the form and saves it. Nothing is written when something is wrong. Exceptions from the
    /// repositories are not caught. After one, saving again carries on from where it stopped.
    /// </summary>
    public async Task<PlantFormResult> SaveAsync(IReadOnlyList<Photo> photos)
    {
        var errors = Plant.Validate(Today).ToList();
        var fieldValues = new List<(Guid Id, string? Value)>();
        foreach (var field in ownFields)
        {
            // A stored value left as it was is kept, even one that no longer fits after the field's
            // kind changed, so it never stops the plant from being saved
            if (Plant.OwnFields.TryGetValue(field.Id, out var before) && FieldInput(field.Id) == ForEditing(field, before))
                continue;
            var stored = OwnFieldValues.Normalize(field, FieldInput(field.Id), out var fieldError);
            if (fieldError is not null)
                errors.Add($"{field.Name}: {fieldError}");
            fieldValues.Add((field.Id, stored));
        }
        if (errors.Count > 0)
            return new PlantFormResult(errors);

        // Only the fields that are there are set. Values of a removed field are left on the plant.
        foreach (var (fieldId, value) in fieldValues)
        {
            if (value is null)
                Plant.OwnFields.Remove(fieldId);
            else
                Plant.OwnFields[fieldId] = value;
        }

        if (SellerText != sellerTextStart)
        {
            seller = await deps.SellerService.FindAsync(SellerText, SellerName.Guess(Plant.Origin), Plant.SellerId, seller);
            storedSeller = null;
            Plant.SellerId = seller.SellerId;
            Plant.Source = seller.Source;
            sellerTextStart = SellerText;
        }

        // A place left as it was stays the same one, also when it was given another name meanwhile
        if (!IsNew && Location == locationStart.Text)
            Plant.PlaceId = locationStart.PlaceId;
        else
        {
            place = await deps.RoomService.FindPlaceAsync(Location, Plant.PlaceId, place);
            Plant.PlaceId = place.PlaceId;
        }

        // What the change is worked out from before the write, and kept once it's written
        if (!written)
        {
            startMoveAtSave = OffersTransition && TrackTransition;
            // A new plant counts from what the form started with, like a duplicate's values
            likesBefore = Original ?? startedWith ?? new Plant();
        }
        var offeredInside = CameInside;

        var created = false;
        Exception? laterError = null;
        // As it is stored, which has more than the draft when another device changed it too
        var saved = Plant;
        if (IsNew)
        {
            var wish = MarkWishGot ? WishHere : null;
            await StoreWhatItPointsAtAsync(Plant);
            try
            {
                await deps.PlantService.CreateAsync(Plant, photos);
            }
            catch
            {
                Stored = await deps.IsStoredAsync(Plant.Id);
                throw;
            }
            created = true;
            written = true;
            IsNew = false;
            Stored = true;
            Original = Plant.Copy();
            Edit = StartEdit();
            if (wish is not null)
            {
                // The plant is saved by now, so a wish that can't be moved is reported apart from the save
                try
                {
                    await deps.WishService.MarkGotAsync(wish.Id, Plant.Id, null);
                }
                catch (Exception ex)
                {
                    laterError = ex;
                }
            }
        }
        else
        {
            var edit = Edit!;
            NameNewRecords(edit);
            // The change is worked out from the version it replaces, so the history doesn't get what another device changed
            async Task WriteAsync(Plant? stored, Plant plant)
            {
                var was = stored ?? Original!;
                await StoreWhatItPointsAtAsync(plant);
                var places = await deps.RoomService.GetPlacesAsync();
                if (!written)
                {
                    likesBefore = was;
                    // By the place it ends up in, which can be the one another device moved it to
                    cameInsideAtSave = offeredInside && PlantService.CameInside(Original!.PlaceId, plant.PlaceId, places);
                    if (cameInsideAtSave && BackQuarantine && !was.InQuarantine)
                    {
                        // Set before the save, so it's one write and the history says it went into quarantine
                        plant.QuarantinedSince = Today;
                        plant.QuarantineDays = QuarantineLength;
                    }
                }
                await deps.PlantService.UpdateAsync(was, plant, label, PotName, MixName, id => places.NameOf(id), FindPot, FeedName,
                    was.PlaceId != plant.PlaceId ? await deps.LampLinesAsync() : null);
            }

            try
            {
                var outcome = await edit.SaveAsync(Plant, deps.ReadAsync, WriteAsync, p => p.Validate(Today));
                if (!outcome.Saved)
                    return new PlantFormResult(outcome.Errors) { NeedsAnswer = outcome.Errors.Count == 0 };
            }
            catch (PartlySavedException ex)
            {
                // The plant is saved, so saving again mustn't record the change a second time
                laterError = ex.InnerException ?? ex;
            }
            written = true;
            saved = edit.Written!;
            Original = saved.Copy();
            // Not when the newer medium was kept, or another device started the move already
            if (startMoveAtSave && !transitionStarted && saved.Medium == Plant.Medium && !saved.InTransition)
            {
                await deps.PlantService.StartTransitionAsync(saved, Today, saved.Medium, null, label);
                transitionStarted = true;
                Original = saved.Copy();
            }
        }

        if (cameInsideAtSave && BackChecked && !checkSaved)
        {
            await deps.PestTreatments.SaveAsync(PestService.StartPlantCheck(saved, Today));
            checkSaved = true;
        }

        // Others of the same species that don't have what was just set are asked before leaving
        var changed = CareLikes.Changed(likesBefore!, saved);
        var others = changed.Count == 0 ? [] : CareLikes.WouldChange(saved, changed, CareLikes.SameSpecies(saved, Plants));
        return others.Count > 0
            ? new PlantFormResult([], created, others, changed, laterError)
            : new PlantFormResult([], created, [], [], laterError);
    }

    // A question can be about a seller or place that is only stored once the plant is
    private void NameNewRecords(RecordEdit edit)
    {
        if (seller?.New is { } newSeller)
            edit.NewNames[newSeller.Id] = newSeller.Name;
        if (place is { New.Count: > 0, PlaceId: { } id })
            edit.NewNames[id] = Location!.Trim();
    }

    /// <summary>
    /// Stores the seller and place typed in the form when the plant about to be written uses them, and links a plant
    /// that only has its seller written in Source.
    /// </summary>
    private async Task StoreWhatItPointsAtAsync(Plant plant)
    {
        if (seller?.New is { } newSeller && plant.SellerId == newSeller.Id)
        {
            // Sync can have brought one with this name, or taken its id, since the form looked
            var found = await deps.SellerService.FindAsync(newSeller.Name, newSeller.Kind, null, seller);
            if (found.New is { } missing)
                await deps.SellerService.AddAsync(missing);
            seller = found with { New = null };
            storedSeller = (newSeller.Id, seller);
        }
        // Also when the plant is written again after a write that failed, since that starts from what was typed
        if (storedSeller is { } link && plant.SellerId == link.Typed)
            (plant.SellerId, plant.Source) = (link.Stored.SellerId, link.Stored.Source);
        if (place is { New.Count: > 0 } && plant.PlaceId == place.PlaceId)
        {
            await deps.RoomService.AddAsync(place);
            place = place with { New = [] };
        }
        if (plant.SellerId is null && (await deps.SellerService.GetSellersAsync()).For(null, plant.Source) is { } written)
            (plant.SellerId, plant.Source) = (written.Id, written.Name);
    }
}

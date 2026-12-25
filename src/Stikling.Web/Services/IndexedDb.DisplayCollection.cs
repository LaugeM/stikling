using System.Globalization;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Orders;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Search;
using Stikling.Core.Settings;
using Stikling.Core.Timeline;
using Stikling.Core.Sync;
using Stikling.Web.Components;
using Strings = Stikling.Web.Resources;

namespace Stikling.Web.Services;

public sealed partial class IndexedDb
{
    /// <summary>
    /// Opened only after a complete read failed. The repositories in this private scope can
    /// skip records and cannot write. Only text, links and search results leave the scope.
    /// Following a link starts a normal page with the original, strict repositories.
    /// It says only what is written in a record that can be read. What is due, how many there are and where
    /// something stood would be worked out from lists that lack something, so none of that is here.
    /// </summary>
    internal sealed class DisplayCollection : IAsyncDisposable
    {
        private readonly AsyncServiceScope scope;
        private readonly IndexedDb source;

        private DisplayCollection(IServiceProvider services)
        {
            scope = services.CreateAsyncScope();
            source = services.GetRequiredService<IndexedDb>();
            var display = Get<IndexedDb>();
            if (ReferenceEquals(source, display))
                throw new InvalidOperationException("Display reads need a separate database instance.");
            display.displaySource = source;
        }

        private T Get<T>() where T : notnull => scope.ServiceProvider.GetRequiredService<T>();

        public ValueTask DisposeAsync() => scope.DisposeAsync();

        internal sealed record Names(EverydayNameBook Everyday, DictionaryBrowser Dictionary, NameSuggester Suggester);

        /// <summary>The search over what can be read, and then the names, which take longer to load.</summary>
        public static async Task SearchAsync(IServiceProvider services, Action<SearchIndex> found, Action<Names> named)
        {
            await using var display = new DisplayCollection(services);
            // The private scope's own, which falls back to the device's language when the settings can't be read
            var names = display.Get<PlantNameService>();
            var everyday = await names.GetEverydayNamesAsync();
            found(await display.Get<SearchService>().LoadAsync(Labels.For, Labels.English, everyday.For));
            named(new(everyday, await display.Get<DictionaryService>().GetBrowserAsync(), await names.GetSuggesterAsync()));
        }

        /// <summary>True for a result whose page has a shorter view, so its link leads somewhere.</summary>
        public static bool CanOpen(SearchItem item) =>
            item.Kind is SearchKind.Plant or SearchKind.Propagation or SearchKind.Place
            || (item.Kind == SearchKind.Note && item.Note?.Source is not
                (NoteSource.Problem or NoteSource.ProblemUpdate or NoteSource.PestCase or NoteSource.PestTreatment));

        internal sealed record Row(string Title, string? Detail = null, string? Href = null);
        internal sealed record Section(string? Title, IReadOnlyList<Row> Rows);

        /// <param name="Warning">What someone could get wrong from the shorter view, said at the top of it.</param>
        internal sealed record Page(string Title, IReadOnlyList<Section> Sections, string? Notes = null, string? Warning = null);

        /// <summary>The shorter view of a page, or null when it has none, and what kinds of records are missing something.</summary>
        /// <param name="failed">The store that stopped the normal page.</param>
        public static async Task<(Page? Page, IReadOnlyList<string> Missing)> PageAsync(
            IServiceProvider services, RouteData route, string? failed = null)
        {
            await using var display = new DisplayCollection(services);
            var page = await display.PageAsync(route);
            var missing = display.source.unreadable.Select(record => record.Store).Append(failed).OfType<string>()
                .Select(Label).Distinct().Order(StringComparer.CurrentCulture).ToList();
            return (page, missing);
        }

        private Task<Page?> PageAsync(RouteData route)
        {
            var type = route.PageType;
            var id = route.RouteValues.GetValueOrDefault("Id") as Guid?;
            if (type == typeof(Pages.Home))
                return TodayAsync();
            if (type == typeof(Pages.Plants))
                return PlantsAsync();
            if (type == typeof(Pages.Propagations))
                return PropagationsAsync();
            if (type == typeof(Pages.PlantDetail) || type == typeof(Pages.PropagationDetail))
                return SubjectAsync(id, type == typeof(Pages.PlantDetail));
            if (type == typeof(Pages.Rooms))
                return RoomsAsync();
            if (type == typeof(Pages.RoomPage) && id is { } placeId)
                return RoomAsync(placeId);
            if (type == typeof(Pages.Settings))
                return SettingsAsync();
            if (type == typeof(Pages.Orders) || type == typeof(Pages.OrderDetail))
                return OrdersAsync(id);
            return Task.FromResult<Page?>(null);
        }

        /// <summary>What the records in a store are called in the app.</summary>
        internal static string Label(string store)
        {
            bool In(params RecordKind[] kinds) => kinds.Any(kind => kind.Name == store);

            if (In(RecordKinds.Plants))
                return Strings.Layout.Plants;
            if (In(RecordKinds.Propagations))
                return Strings.Propagations.ListTitle;
            if (In(RecordKinds.Timeline, RecordKinds.ReceivedHistories, RecordKinds.Measurements))
                return Strings.PlantDetail.History;
            if (In(RecordKinds.CareLogs, RecordKinds.PropagationCareLogs, RecordKinds.CareIntervals, RecordKinds.OwnCareKinds,
                    RecordKinds.PutOffs, RecordKinds.TreatmentPlans, RecordKinds.FeedMixings))
                return Strings.Layout.GroupCare;
            if (In(RecordKinds.Places, RecordKinds.PlaceReadings, RecordKinds.GrowLights))
                return Strings.Layout.Rooms;
            if (In(RecordKinds.Photos, RecordKinds.PhotoMarks, RecordKinds.PhotoMarkups))
                return Strings.Shared.UnreadablePhotos;
            if (In(RecordKinds.Pots, RecordKinds.SoilMixes, RecordKinds.Products, RecordKinds.Feeds, RecordKinds.TreatmentRecipes,
                    RecordKinds.Supplies, RecordKinds.SupplyEntries, RecordKinds.SoilBatches, RecordKinds.BatchMixings))
                return Strings.Layout.Supplies;
            if (In(RecordKinds.PestCases, RecordKinds.PestTreatments, RecordKinds.Problems, RecordKinds.ProblemUpdates))
                return Strings.Layout.Pests;
            if (In(RecordKinds.Orders, RecordKinds.OrderItems, RecordKinds.Sellers))
                return Strings.Orders.ListTitle;
            if (In(RecordKinds.Settings))
                return Strings.Layout.Settings;
            return Strings.Shared.UnreadableOther;
        }

        private static Row PlantRow(Plant plant, Places places, string? pottedWith = null) =>
            new(plant.DisplayName, Detail(plant.CollectionNumber, places.NameOf(plant.PlaceId),
                    plant.InCollection ? null : Labels.StatusOf(plant, pottedWith)),
                $"plants/{plant.Id}");

        private static Row CuttingRow(Propagation cutting, Places places) =>
            new(cutting.ListName, Detail(cutting.CollectionNumber, places.NameOf(cutting.PlaceId), Labels.Date(cutting.StartedOn)),
                $"propagations/{cutting.Id}");

        private static string Detail(params string?[] parts) =>
            string.Join(" · ", parts.Where(p => !string.IsNullOrWhiteSpace(p)));

        private static List<Row> Sorted(IEnumerable<Row> rows) =>
            [.. rows.OrderBy(row => row.Title, StringComparer.CurrentCultureIgnoreCase)];

        private async Task<Page?> PlantsAsync()
        {
            var places = await Get<IPlaceRepository>().GetPlacesAsync();
            var plants = await Get<IPlantRepository>().GetAllAsync();
            var byId = plants.ToDictionary(plant => plant.Id);
            Row RowFor(Plant plant) =>
                PlantRow(plant, places,
                    plant.PottedWithPlantId is { } id && byId.TryGetValue(id, out var pottedWith)
                        ? pottedWith.DisplayName
                        : null);
            return new(Strings.Layout.Plants,
            [
                new(null, Sorted(plants.Where(p => !p.IsGone).Select(RowFor))),
                new(Strings.Plants.ListStatusGone, Sorted(plants.Where(p => p.IsGone).Select(RowFor)))
            ]);
        }

        private async Task<Page?> PropagationsAsync()
        {
            var places = await Get<IPlaceRepository>().GetPlacesAsync();
            var cuttings = await Get<IPropagationRepository>().GetAllAsync();
            return new(Strings.Propagations.ListTitle,
            [
                new(null, Sorted(cuttings.Where(p => p.IsActive).Select(p => CuttingRow(p, places)))),
                new(Strings.Propagations.ListProgressFinished, Sorted(cuttings.Where(p => !p.IsActive).Select(p => CuttingRow(p, places))))
            ]);
        }

        private async Task<Page?> SubjectAsync(Guid? id, bool isPlant)
        {
            if (id is not { } subjectId)
                return null;

            var places = await Get<IPlaceRepository>().GetPlacesAsync();
            Row subject;
            string? notes;
            if (isPlant && await Get<IPlantRepository>().GetAsync(subjectId) is { } plant)
            {
                subject = PlantRow(plant, places);
                notes = plant.Notes;
            }
            else if (!isPlant && await Get<IPropagationRepository>().GetAsync(subjectId) is { } cutting)
            {
                subject = CuttingRow(cutting, places);
                notes = cutting.Notes;
            }
            else
                return null;

            var time = Get<TimeProvider>();
            var entries = await Get<ITimelineRepository>().GetForAsync(subjectId);
            var history = entries.Select(e => new Row(
                Detail(Labels.Date(time.LocalDay(e.OccurredAt)), Timeline.KindLabel(e)),
                e.Kind == TimelineKind.Note ? e.Text : HistoryText.Show(e, Labels.For, Labels.English, CultureInfo.CurrentUICulture)));
            return new(subject.Title, [new(Strings.PlantDetail.History, [.. history])], Detail(subject.Detail, notes));
        }

        // The room service decides what counts as in use, the same as on the normal pages
        private async Task<Page?> RoomsAsync()
        {
            var rooms = Get<RoomService>();
            return new(Strings.Layout.Rooms,
            [
                new(null, [.. (await rooms.GetAllAsync()).Select(room => new Row(room.Name, Href: $"rooms/{room.Id}"))]),
                new(Strings.Moving.BeforeTheMove, [.. (await rooms.GetBeforeMoveAsync()).Select(room => new Row(room.Name,
                    room.LeftOn is { } left ? Core.Text.Format.F(Strings.Moving.LeftOn, Labels.Date(left)) : null, $"rooms/{room.Id}"))])
            ]);
        }

        private async Task<Page?> RoomAsync(Guid id)
        {
            var rooms = Get<RoomService>();
            if (await rooms.GetPageAsync(id) is not { } room)
                return null;
            var places = await rooms.GetPlacesAsync();
            var left = room.Place.LeftOn ?? room.Room?.LeftOn;
            return new(room.Name,
            [
                new(Strings.Shared.UnreadableSpots, [.. room.Spots.Select(spot => new Row(spot.Name, Href: $"rooms/{spot.Id}"))]),
                new(Strings.Layout.Plants, [.. room.Plants.Select(p => PlantRow(p.Plant, places))]),
                new(Strings.Propagations.ListTitle, [.. room.Propagations.Select(p => CuttingRow(p.Propagation, places))])
            ], left is { } day ? Core.Text.Format.F(Strings.Moving.FromBeforeTheMove, Labels.Date(day)) : null);
        }

        // Nothing that is due: the record that can't be read may be the one that says it is done, and a second
        // spray or repotting can harm the plant
        private async Task<Page?> TodayAsync()
        {
            var places = await Get<IPlaceRepository>().GetPlacesAsync();
            var plants = await Get<IPlantRepository>().GetAllAsync();
            var cuttings = await Get<IPropagationRepository>().GetAllAsync();
            return new(Strings.Layout.Today,
            [
                new(Strings.Layout.Plants, Sorted(plants.Where(p => p.InCollection).Select(p => PlantRow(p, places)))),
                new(Strings.Propagations.ListTitle, Sorted(cuttings.Where(p => p.IsActive).Select(p => CuttingRow(p, places))))
            ], Warning: Strings.Shared.UnreadableToday);
        }

        private async Task<Page?> SettingsAsync()
        {
            var rows = new List<Row>
            {
                new(Strings.Layout.Rooms, Href: "rooms"),
                new(Strings.Settings.BackupAndStorage, Href: "backup"),
                new(Strings.Layout.Help, Href: "help/data#unreadable")
            };
            if (await Get<SettingsService>().GetSavedAsync() is { } settings)
            {
                var theme = settings.Theme switch
                {
                    ThemeMode.Light => Strings.Settings.ThemeLight,
                    ThemeMode.Dark => Strings.Settings.ThemeDark,
                    _ => Strings.Settings.ThemeSystem
                };
                rows.Add(new(Strings.Settings.Theme, theme));
                rows.Add(new(Strings.Settings.DailyRound, settings.DailyRound ? Strings.Common.Yes : Strings.Common.No));
                rows.Add(new(Strings.Settings.PhotoReminder, settings.PhotoReminder ? Strings.Common.Yes : Strings.Common.No));
                rows.Add(new(Strings.Settings.WateringReminder, settings.WateringReminder ? Strings.Common.Yes : Strings.Common.No));
            }
            return new(Strings.Settings.Title, [new(null, rows)]);
        }

        private async Task<Page?> OrdersAsync(Guid? id)
        {
            var orders = await Get<OrderService>().GetAllAsync();
            if (id is null)
                return new(Strings.Orders.ListTitle, [new(null, [.. orders.Select(o => new Row(o.SellerName ?? Strings.Orders.ListTitle,
                    Labels.Date(o.Order.OrderedOn), $"orders/{o.Order.Id}"))])]);
            if (orders.FirstOrDefault(o => o.Order.Id == id) is not { } view)
                return null;
            return new(view.SellerName ?? Strings.Orders.ListTitle,
                [new(null, [.. view.Items.Select(item => new Row(item.DisplayName))])], view.Order.Notes);
        }
    }
}

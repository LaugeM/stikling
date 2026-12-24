using System.Globalization;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Search;
using Stikling.Core.Settings;
using Stikling.Core.Timeline;
using Stikling.Core.Today;
using Stikling.Web.Components;
using Strings = Stikling.Web.Resources;

namespace Stikling.Web.Services;

public sealed partial class IndexedDb
{
    /// <summary>
    /// Opened only after a complete read failed. The repositories in this private scope can
    /// skip records and cannot write. Only text, links and search results leave the scope.
    /// Following a link starts a normal page with the original, strict repositories.
    /// </summary>
    internal sealed class DisplayCollection : IAsyncDisposable
    {
        private readonly AsyncServiceScope scope;

        private DisplayCollection(IServiceProvider services)
        {
            scope = services.CreateAsyncScope();
            var source = services.GetRequiredService<IndexedDb>();
            var display = Get<IndexedDb>();
            if (ReferenceEquals(source, display))
                throw new InvalidOperationException("Display reads need a separate database instance.");
            display.displaySource = source;
        }

        private T Get<T>() where T : notnull => scope.ServiceProvider.GetRequiredService<T>();

        public ValueTask DisposeAsync() => scope.DisposeAsync();

        public static async Task<SearchIndex> SearchAsync(IServiceProvider services)
        {
            await using var display = new DisplayCollection(services);
            return await display.Get<SearchService>().LoadAsync(Labels.For, Labels.English);
        }

        internal sealed record Row(string Title, string? Detail = null, string? Href = null);
        internal sealed record Page(string Title, IEnumerable<Row> Rows, string? Notes = null);

        public static async Task<Page?> PageAsync(IServiceProvider services, RouteData route)
        {
            await using var display = new DisplayCollection(services);
            var type = route.PageType;
            var id = route.RouteValues.GetValueOrDefault("Id") as Guid?;
            if (type == typeof(Pages.Home))
                return await display.TodayAsync();
            if (type == typeof(Pages.Plants) || type == typeof(Pages.Propagations))
                return await display.ListAsync(type == typeof(Pages.Plants));
            if (type == typeof(Pages.PlantDetail) || type == typeof(Pages.PropagationDetail))
                return await display.SubjectAsync(id, type == typeof(Pages.PlantDetail));
            if (type == typeof(Pages.Rooms) || type == typeof(Pages.RoomPage))
                return await display.RoomsAsync(id);
            if (type == typeof(Pages.SpotHistoryPage) && id is { } placeId)
                return await display.SpotHistoryAsync(placeId);
            if (type == typeof(Pages.Settings))
                return await display.SettingsAsync();
            if (type == typeof(Pages.Orders) || type == typeof(Pages.OrderDetail))
                return await display.OrdersAsync(id);
            return null;
        }

        private static Row PlantRow(Plant plant, Places places) =>
            new(plant.DisplayName, Detail(plant.CollectionNumber, places.NameOf(plant.PlaceId), Labels.For(plant.Status)),
                $"plants/{plant.Id}");

        private static Row CuttingRow(Propagation cutting, Places places) =>
            new(cutting.ListName, Detail(cutting.CollectionNumber, places.NameOf(cutting.PlaceId), Labels.Date(cutting.StartedOn)),
                $"propagations/{cutting.Id}");

        private static string Detail(params string?[] parts) =>
            string.Join(" · ", parts.Where(p => !string.IsNullOrWhiteSpace(p)));

        private async Task<Page> ListAsync(bool plants)
        {
            var places = await Get<IPlaceRepository>().GetPlacesAsync();
            return plants
                ? new(Strings.Layout.Plants, (await Get<IPlantRepository>().GetAllAsync())
                    .Select(p => PlantRow(p, places)).OrderBy(r => r.Title))
                : new(Strings.Propagations.ListTitle, (await Get<IPropagationRepository>().GetAllAsync())
                    .Select(p => CuttingRow(p, places)).OrderBy(r => r.Title));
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
            return new(subject.Title, history.Prepend(new(Strings.PlantDetail.History)), Detail(subject.Detail, notes));
        }

        private async Task<Page?> RoomsAsync(Guid? id)
        {
            var places = await Get<IPlaceRepository>().GetPlacesAsync();
            if (id is null)
                return new(Strings.Layout.Rooms, places.Rooms.Select(r => new Row(r.Name, Href: $"rooms/{r.Id}")));
            if (places.Find(id) is not { } room)
                return null;
            var plants = await Get<IPlantRepository>().GetAllAsync();
            var cuttings = await Get<IPropagationRepository>().GetAllAsync();
            return new(places.NameOf(room.Id) ?? room.Name,
                places.SpotsIn(room.Id).Select(s => new Row(s.Name, Href: $"rooms/{s.Id}"))
                    .Concat(plants.Where(p => places.IsIn(p.PlaceId, room.Id)).Select(p => PlantRow(p, places)))
                    .Concat(cuttings.Where(p => places.IsIn(p.PlaceId, room.Id)).Select(p => CuttingRow(p, places)))
                    .Append(new(Strings.Shared.SpotHistoryPageTitle, Href: $"rooms-and-tags/history/{room.Id}")));
        }

        private async Task<Page?> SpotHistoryAsync(Guid id)
        {
            if (await Get<SpotHistoryService>().GetAsync(id) is not { } place)
                return null;
            return new(Core.Text.Format.F(Strings.Shared.SpotHistoryTitle, place.Name), place.Plants.Select(row =>
                new Row(row.Plant.DisplayName, string.Join(" · ", row.Stays.Select(stay =>
                    Detail(Pages.SpotHistoryPage.Ending(stay.Ending), Pages.SpotHistoryPage.Period(stay)))),
                    $"plants/{row.Plant.Id}")));
        }

        private async Task<Page> TodayAsync()
        {
            var time = Get<TimeProvider>();
            var data = await Get<TodayService>().LoadAsync();
            var sections = TodaySections.For(data, time.Today(), time).Shown();
            var rows = TodayNotice.Parts(sections).Select(text => new Row(text)).ToList();
            rows.Add(new(Strings.Layout.Plants, Href: "plants"));
            rows.AddRange(data.Plants.Where(p => p.InCollection).Select(p => PlantRow(p, data.Places)));
            rows.Add(new(Strings.Propagations.ListTitle, Href: "propagations"));
            rows.AddRange(data.Propagations.Where(p => p.IsActive).Select(p => CuttingRow(p, data.Places)));
            return new(Strings.Layout.Today, rows);
        }

        private async Task<Page> SettingsAsync()
        {
            var rooms = await Get<RoomService>().GetAllAsync();
            var rows = new List<Row>
            {
                new(Strings.Layout.Rooms, Core.Text.Plural.Of(rooms.Count, Strings.Settings.Room_One, Strings.Settings.Room_Other), "rooms"),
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
            return new(Strings.Settings.Title, rows);
        }

        private async Task<Page?> OrdersAsync(Guid? id)
        {
            var orders = await Get<OrderService>().GetAllAsync();
            if (id is null)
                return new(Strings.Orders.ListTitle, orders.Select(o => new Row(o.SellerName ?? Strings.Orders.ListTitle,
                    Labels.Date(o.Order.OrderedOn), $"orders/{o.Order.Id}")));
            if (orders.FirstOrDefault(o => o.Order.Id == id) is not { } view)
                return null;
            return new(view.SellerName ?? Strings.Orders.ListTitle,
                view.Items.Select(item => new Row(item.DisplayName)), view.Order.Notes);
        }
    }
}

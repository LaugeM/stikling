using Stikling.Core.Models;

namespace Stikling.Core.Today;

/// <summary>A plant whose outer pot is to be emptied, with the watering the reminder comes from.</summary>
public sealed record OuterPotDue(Plant Plant, Guid CareLogId);

/// <summary>What the "Empty the outer pot" card shows, and when the next reminder still waiting becomes due.</summary>
public sealed record OuterPotReminders(IReadOnlyList<OuterPotDue> Due, DateTimeOffset? NextDueAt)
{
    public static readonly OuterPotReminders None = new([], null);

    /// <summary>How long after watering the reminder comes, when the setting hasn't been touched.</summary>
    public const int DefaultMinutes = 60;

    /// <summary>The wait in minutes, or 0 when the reminder is off.</summary>
    public static int WaitMinutes(UserSettings settings) => Math.Max(settings.EmptyOuterPotMinutes ?? DefaultMinutes, 0);

    /// <summary>
    /// Plants in the collection that stand in an outer pot without water kept in it, and whose
    /// latest watering logged on the day it happened is not yet ticked and is at least the wait old.
    /// Only Watered counts, not topping up or an own kind of care. A watering logged later for an
    /// earlier day says nothing about water standing now, so it doesn't hide one from today. The
    /// reminder is for the day of the watering, or the day it comes due when that is after midnight,
    /// so a day ahead (with a shifted clock) doesn't show today's.
    /// </summary>
    public static OuterPotReminders Find(
        IEnumerable<Plant> plants,
        IEnumerable<CareLog> careLogs,
        UserSettings settings,
        TimeProvider time) =>
        Find(plants, careLogs, settings, time, logsByPlant: null);

    internal static OuterPotReminders Find(
        IEnumerable<Plant> plants,
        IEnumerable<CareLog> careLogs,
        UserSettings settings,
        TimeProvider time,
        ILookup<Guid, CareLog>? logsByPlant)
    {
        var wait = WaitMinutes(settings);
        if (wait == 0)
            return None;

        var eligible = new List<Plant>();
        foreach (var plant in plants)
        {
            if (!plant.IsDeleted && plant.InCollection && plant.OuterPotId is not null && !plant.WaterInOuterPot)
                eligible.Add(plant);
        }
        if (eligible.Count == 0)
            return None;

        eligible = eligible.OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase).ToList();
        var now = time.GetUtcNow();
        var today = time.Today();

        Dictionary<Guid, CareLog>? latest = null;
        if (logsByPlant is null)
        {
            var eligibleIds = new HashSet<Guid>(eligible.Count);
            for (var i = 0; i < eligible.Count; i++)
                eligibleIds.Add(eligible[i].Id);

            latest = [];
            foreach (var l in careLogs)
            {
                if (l.IsDeleted || l.Kind != CareKind.Watered || l.OwnKindId is not null || !eligibleIds.Contains(l.PlantId))
                    continue;
                if (time.LocalDay(l.CreatedAt) != l.OccurredOn)
                    continue;
                if (!latest.TryGetValue(l.PlantId, out var best) || l.CreatedAt > best.CreatedAt)
                    latest[l.PlantId] = l;
            }
        }

        var due = new List<OuterPotDue>();
        DateTimeOffset? next = null;
        for (var i = 0; i < eligible.Count; i++)
        {
            var plant = eligible[i];
            CareLog? log = logsByPlant is not null
                ? LatestSameDayWatering(logsByPlant[plant.Id], time)
                : latest!.GetValueOrDefault(plant.Id);
            if (log is null || log.OuterPotEmptiedAt is not null)
                continue;
            var dueAt = log.CreatedAt.AddMinutes(wait);
            if (log.OccurredOn != today && time.LocalDay(dueAt) != today)
                continue;

            if (dueAt <= now)
                due.Add(new OuterPotDue(plant, log.Id));
            else if (next is null || dueAt < next)
                next = dueAt;
        }

        return new OuterPotReminders(due, next);
    }

    internal sealed class Prepared
    {
        private readonly List<(Plant Plant, Guid CareLogId, DateOnly OccurredOn, DateTimeOffset DueAt, DateOnly DueLocalDay)> items;

        private Prepared(List<(Plant Plant, Guid CareLogId, DateOnly OccurredOn, DateTimeOffset DueAt, DateOnly DueLocalDay)> items) =>
            this.items = items;

        public static Prepared Build(
            IReadOnlyList<Plant> activePlants,
            ILookup<Guid, CareLog> logsByPlant,
            UserSettings settings,
            TimeProvider time)
        {
            var wait = WaitMinutes(settings);
            if (wait == 0)
                return new([]);

            var eligible = new List<Plant>();
            for (var i = 0; i < activePlants.Count; i++)
            {
                var p = activePlants[i];
                if (p.OuterPotId is not null && !p.WaterInOuterPot)
                    eligible.Add(p);
            }
            if (eligible.Count == 0)
                return new([]);

            eligible = eligible.OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase).ToList();
            var items = new List<(Plant, Guid, DateOnly, DateTimeOffset, DateOnly)>();
            for (var i = 0; i < eligible.Count; i++)
            {
                var plant = eligible[i];
                var log = LatestSameDayWatering(logsByPlant[plant.Id], time);
                if (log is null || log.OuterPotEmptiedAt is not null)
                    continue;
                var dueAt = log.CreatedAt.AddMinutes(wait);
                items.Add((plant, log.Id, log.OccurredOn, dueAt, time.LocalDay(dueAt)));
            }
            return new(items);
        }

        public OuterPotReminders On(DateOnly today, DateTimeOffset now)
        {
            if (items.Count == 0)
                return None;

            List<OuterPotDue>? due = null;
            DateTimeOffset? next = null;
            for (var i = 0; i < items.Count; i++)
            {
                var (plant, logId, occurredOn, dueAt, dueLocalDay) = items[i];
                if (occurredOn != today && dueLocalDay != today)
                    continue;

                if (dueAt <= now)
                {
                    due ??= [];
                    due.Add(new OuterPotDue(plant, logId));
                }
                else if (next is null || dueAt < next)
                {
                    next = dueAt;
                }
            }

            return due is null && next is null ? None : new OuterPotReminders(due ?? [], next);
        }
    }

    private static CareLog? LatestSameDayWatering(IEnumerable<CareLog> plantLogs, TimeProvider time)
    {
        CareLog? best = null;
        foreach (var l in plantLogs)
        {
            if (l.IsDeleted || l.Kind != CareKind.Watered || l.OwnKindId is not null)
                continue;
            if (time.LocalDay(l.CreatedAt) != l.OccurredOn)
                continue;
            if (best is null || l.CreatedAt > best.CreatedAt)
                best = l;
        }
        return best;
    }
}

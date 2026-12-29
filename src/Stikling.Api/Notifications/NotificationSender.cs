using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Data;

namespace Stikling.Api.Notifications;

/// <summary>
/// One run of the job that sends the daily notifications. The job is started every 15 minutes, and
/// sends each person's text for the day when their time has come. The server only sends text the
/// device made, and nothing here looks at the person's records. People are read, claimed and saved
/// <see cref="BatchSize"/> at a time, since most of them are due at the same moment in the morning and
/// the database is small. <see cref="Batches"/> of those run side by side, each with a database context
/// of its own, so one push service that is slow to answer can't hold up everyone after them until their
/// day counts as missed.
/// </summary>
public class NotificationSender(IServiceScopeFactory scopes, IPushSender push, TimeProvider clock, ILogger<NotificationSender> logger)
{
    /// <summary>How many people are read and saved together.</summary>
    public const int BatchSize = 50;

    /// <summary>How many batches are worked on at the same time.</summary>
    public const int Batches = 8;

    /// <summary>How many messages are on their way at the same time, in all the batches together.</summary>
    public const int Parallelism = 32;

    internal const int MaxPeoplePerRun = 1000;

    /// <summary>A person whose day is due: what the schedule said, and what it says once the day is claimed.</summary>
    private sealed record Turn(Guid PersonId, DateTimeOffset Due, DateOnly? Previous, DateOnly Day, DateTimeOffset? Next)
    {
        /// <summary>The message, or null when there is nothing to send that day or it was missed by too long.</summary>
        public string? Payload { get; init; }
    }

    // Null when sending threw, so nobody knows whether the message got through
    private sealed record Outcome(Guid PersonId, Guid SubscriptionId, PushResult? Result);

    public async Task RunAsync(CancellationToken cancellationToken)
    {
        // Leave two minutes of the five minute job for what has to finish: active pushes, and a claim and
        // giving it back, which can each be tried again for over half a minute when the database is away.
        using var deadline = new CancellationTokenSource(TimeSpan.FromMinutes(3), clock);
        using var stop = CancellationTokenSource.CreateLinkedTokenSource(deadline.Token, cancellationToken);
        try
        {
            await SendDueAsync(stop.Token);
        }
        catch (OperationCanceledException) when (stop.IsCancellationRequested)
        {
            // Unclaimed days and pushes that never started are due again next run.
            logger.LogWarning("Notification run stopped early ({Reason}).", deadline.IsCancellationRequested ? "deadline" : "cancelled");
        }
    }

    private async Task SendDueAsync(CancellationToken cancellationToken)
    {
        var now = clock.GetUtcNow();
        List<Guid> due;
        await using (var scope = scopes.CreateAsyncScope())
        {
            due = await scope.ServiceProvider.GetRequiredService<StiklingDbContext>().NotificationSchedules.AsNoTracking()
                .Where(s => s.NextSendAt <= now)
                .OrderBy(s => s.NextSendAt).ThenBy(s => s.PersonId)
                .Take(MaxPeoplePerRun)
                .Select(s => s.PersonId)
                .ToListAsync(cancellationToken);
        }

        using var sending = new SemaphoreSlim(Parallelism);
        await Parallel.ForEachAsync(
            due.Chunk(BatchSize),
            new ParallelOptions { MaxDegreeOfParallelism = Batches, CancellationToken = cancellationToken },
            async (people, cancel) =>
            {
                // A DbContext is for one thing at a time, so each batch gets its own
                await using var scope = scopes.CreateAsyncScope();
                var db = scope.ServiceProvider.GetRequiredService<StiklingDbContext>();
                try
                {
                    await SendToAsync(db, people, now, sending, cancel);
                }
                catch (Exception e) when (e is not OperationCanceledException)
                {
                    // The other batches go on. Anyone claimed before it failed isn't tried again, so nobody is sent the day twice.
                    // Only the kind of error is logged, since a message from deeper down could quote a push endpoint
                    logger.LogError("Sending notifications to {People} people failed ({Error}).", people.Length, e.GetType().Name);
                }
            });
    }

    private async Task SendToAsync(StiklingDbContext db, Guid[] people, DateTimeOffset now, SemaphoreSlim sending, CancellationToken cancellationToken)
    {
        var schedules = await db.NotificationSchedules.AsNoTracking()
            .Where(s => people.Contains(s.PersonId) && s.NextSendAt <= now)
            .ToListAsync(cancellationToken);
        var turns = schedules.Select(s => TurnOf(s, now)).OfType<Turn>().ToList();
        if (turns.Count == 0)
            return;

        // Read before the days are claimed, so as little as possible can go wrong between claiming and sending
        var withText = turns.Where(t => t.Payload is not null).Select(t => t.PersonId).ToList();
        var subscriptions = withText.Count == 0
            ? []
            : await db.PushSubscriptions.AsNoTracking().Where(s => withText.Contains(s.PersonId)).ToListAsync(cancellationToken);

        // The days are claimed before anything is pushed, so a run that overlaps this one (a slow job
        // still going when the next starts) finds the claims taken and leaves those people alone.
        // Once the update starts we need its result, even if the run stops.
        cancellationToken.ThrowIfCancellationRequested();
        var claim = Guid.NewGuid();
        HashSet<Guid> claimed;
        try
        {
            claimed = (await ClaimAsync(db, claim, turns, CancellationToken.None)).ToHashSet();
        }
        catch
        {
            // The claim may have gone through without an answer. Nothing has been pushed yet, so the days
            // can safely be given back for the next run
            await GiveBackAsync(db, claim, turns, CancellationToken.None);
            throw;
        }
        var mine = turns.Where(t => claimed.Contains(t.PersonId)).ToDictionary(t => t.PersonId);

        var devices = subscriptions
            .Where(s => mine.ContainsKey(s.PersonId))
            .OrderBy(s => s.PersonId)
            .ToList();
        var start = devices
            .Select(s => s.PersonId)
            .Distinct()
            .ToDictionary(id => id, _ => new Lazy<bool>(() => !cancellationToken.IsCancellationRequested));

        var outcomes = await Task.WhenAll(devices
            .Select(s => PushAsync(s, mine[s.PersonId].Payload!, sending, start[s.PersonId])));

        // Nothing got through and a push service failed: give the day back, so the next run tries again.
        // The 2 hour rule bounds how long that goes on. This is saved first, since it is what someone would miss
        var failed = outcomes
            .GroupBy(o => o.PersonId)
            .Where(devices => devices.All(o => o.Result is PushResult.Failed or PushResult.Gone) && devices.Any(o => o.Result == PushResult.Failed))
            .Select(devices => mine[devices.Key])
            .ToList();
        if (failed.Count > 0)
            await GiveBackAsync(db, claim, failed, CancellationToken.None);

        var sent = outcomes.Where(o => o.Result == PushResult.Sent).Select(o => o.SubscriptionId).ToList();
        if (sent.Count > 0)
        {
            await db.PushSubscriptions.Where(s => sent.Contains(s.Id))
                .ExecuteUpdateAsync(set => set.SetProperty(s => s.LastSentAt, (DateTimeOffset?)now), CancellationToken.None);
        }

        // Deleted by id, so one that is already gone isn't an error
        var gone = outcomes.Where(o => o.Result == PushResult.Gone).Select(o => o.SubscriptionId).ToList();
        if (gone.Count > 0)
            await db.PushSubscriptions.Where(s => gone.Contains(s.Id)).ExecuteDeleteAsync(CancellationToken.None);
    }

    // Null for a schedule that can't be read, which is left as it is and doesn't stop the others in its batch
    private Turn? TurnOf(NotificationSchedule schedule, DateTimeOffset now)
    {
        try
        {
            var due = schedule.NextSendAt!.Value;
            NotificationRules.TryParseTimeZone(schedule.TimeZone, out var zone);
            var day = NotificationRules.LocalDay(due, zone);
            var days = NotificationRules.ReadDays(schedule.DaysJson);
            var today = days.FirstOrDefault(d => d.Day == day);
            var next = NotificationRules.NextSendAt(schedule.TimeZone, schedule.NotifyAt, days, day, now);

            // A day missed by too long, like when the job was stopped, is not sent late
            var send = !string.IsNullOrWhiteSpace(today?.Text) && now - due <= NotificationRules.MissedAfter;
            return new Turn(schedule.PersonId, due, schedule.LastSentOn, day, next)
            {
                Payload = send
                    ? JsonSerializer.Serialize(new { title = string.IsNullOrWhiteSpace(today!.Title) ? "Today in Stikling" : today.Title, body = today.Text, tag = "today", url = "/" })
                    : null,
            };
        }
        catch (Exception e)
        {
            logger.LogError("A person's notification schedule could not be read ({Error}).", e.GetType().Name);
            return null;
        }
    }

    private async Task<Outcome> PushAsync(StoredPushSubscription subscription, string payload, SemaphoreSlim sending, Lazy<bool> start)
    {
        await sending.WaitAsync(CancellationToken.None);
        try
        {
            // Decide once per person when their first push gets a slot, so a stopped run either
            // finishes every device for a started person or leaves the whole person for next run.
            if (!start.Value)
                return new Outcome(subscription.PersonId, subscription.Id, PushResult.Failed);
            var target = new PushTarget(subscription.Endpoint, subscription.P256dh, subscription.Auth);
            var result = await push.SendAsync(target, payload, NotificationRules.Ttl, CancellationToken.None);
            if (result == PushResult.Failed)
                logger.LogWarning("A push message was not delivered.");
            return new Outcome(subscription.PersonId, subscription.Id, result);
        }
        catch (Exception e)
        {
            logger.LogError("Sending a push message failed ({Error}).", e.GetType().Name);
            return new Outcome(subscription.PersonId, subscription.Id, null);
        }
        finally
        {
            sending.Release();
        }
    }

    /// <summary>
    /// Marks these days as sent and gives back the people it did that for. Someone whose next send is no
    /// longer what was read has been claimed by another run, or has changed their time. EF Core runs this
    /// again when the connection drops. If the first try went through and only its answer was lost, the
    /// second changes nothing, and still finds the days by the id of the claim.
    /// </summary>
    private static Task<List<Guid>> ClaimAsync(StiklingDbContext db, Guid claim, List<Turn> turns, CancellationToken cancellationToken)
    {
        var json = Json(turns);
        return db.Database.SqlQuery<Guid>($"""
            UPDATE s
            SET s.[LastSentOn] = t.[Day], s.[NextSendAt] = t.[Next], s.[ClaimId] = {claim}
            FROM [NotificationSchedules] AS s
            INNER JOIN OPENJSON({json}) WITH ([PersonId] uniqueidentifier, [Due] datetimeoffset, [Day] date, [Next] datetimeoffset) AS t
                ON s.[PersonId] = t.[PersonId]
            WHERE s.[NextSendAt] = t.[Due];

            SELECT s.[PersonId] AS [Value]
            FROM [NotificationSchedules] AS s
            INNER JOIN OPENJSON({json}) WITH ([PersonId] uniqueidentifier) AS t
                ON s.[PersonId] = t.[PersonId]
            WHERE s.[ClaimId] = {claim};
            """).ToListAsync(cancellationToken);
    }

    /// <summary>
    /// Undoes the claim for these people, except where the schedule has changed since or another run has
    /// claimed it. EF Core doesn't try <c>ExecuteSqlAsync</c> again on its own, and batches that give back at
    /// the same moment can deadlock. Without another try a whole batch would miss the day. A second try after
    /// a first that went through finds the claim gone and changes nothing.
    /// </summary>
    private static Task GiveBackAsync(StiklingDbContext db, Guid claim, List<Turn> turns, CancellationToken cancellationToken)
    {
        var json = Json(turns);
        return db.RetryingAsync(() => db.Database.ExecuteSqlAsync($"""
            UPDATE s
            SET s.[LastSentOn] = t.[Previous], s.[NextSendAt] = t.[Due], s.[ClaimId] = NULL
            FROM [NotificationSchedules] AS s
            INNER JOIN OPENJSON({json}) WITH ([PersonId] uniqueidentifier, [Due] datetimeoffset, [Previous] date, [Day] date, [Next] datetimeoffset) AS t
                ON s.[PersonId] = t.[PersonId]
            WHERE s.[ClaimId] = {claim}
                AND s.[LastSentOn] = t.[Day]
                AND (s.[NextSendAt] = t.[Next] OR (s.[NextSendAt] IS NULL AND t.[Next] IS NULL))
            """, cancellationToken));
    }

    // Without the message, which the database has no use for
    private static string Json(IEnumerable<Turn> turns) =>
        JsonSerializer.Serialize(turns.Select(t => new { t.PersonId, t.Due, t.Previous, t.Day, t.Next }));
}

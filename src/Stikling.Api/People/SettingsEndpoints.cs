using Stikling.Api.Auth;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Data;
using Stikling.Api.Sync;
using Stikling.Core.Sync;

namespace Stikling.Api.People;

public static class SettingsEndpoints
{
    /// <summary>
    /// <c>/me/settings</c>: the caller's own settings record from the app. GET gives it, or 204
    /// when none has been sent yet. PUT sends one, and the newest version is kept and returned.
    /// </summary>
    public static IEndpointRouteBuilder MapSettings(this IEndpointRouteBuilder app)
    {
        var settings = app.MapGroup("/me/settings").RequireAuthorization(ClerkAuthentication.SignedInPolicy).WithJsonBodyLimit(JsonBodyLimits.Record);

        settings.MapGet("", async (CurrentPerson current, StiklingDbContext db) =>
        {
            var person = await current.FindOrCreateAsync();
            var data = await db.PersonSettings
                .Where(s => s.PersonId == person.Id)
                .Select(s => s.Data)
                .SingleOrDefaultAsync();

            return data is null ? Results.NoContent() : Send(data);
        });

        settings.MapPut("", async (JsonElement data, HttpRequest request, CurrentPerson current, StiklingDbContext db, TimeProvider clock) =>
        {
            if ((SyncRules.Problem(data, clock.GetUtcNow()) ?? SyncRules.StoredProblem(data.GetRawText())) is { } problem)
                return Results.ValidationProblem(new Dictionary<string, string[]> { ["settings"] = [problem] });

            RecordStamp.TryRead(data, out var stamp);
            var person = await current.FindOrCreateAsync();

            var first = request.Headers.IfNoneMatch == "*";
            return await db.RetryingAsync(async () =>
            {
                await using var transaction = await db.Database.BeginTransactionAsync();
                var kept = await KeepNewestAsync(db, person.Id, stamp, data.GetRawText(), first);
                await transaction.CommitAsync();
                return kept;
            });
        });

        return app;
    }

    private static IResult Send(string stored) =>
        Results.Text(JsonText.IsWhole(stored) ? stored : SentRecord.OfSettings(stored).GetRawText(), "application/json");

    /// <summary>Saves the settings if they are newer than the ones here, and returns whichever is kept.</summary>
    private static async Task<IResult> KeepNewestAsync(StiklingDbContext db, Guid personId, RecordStamp stamp, string data, bool first)
    {
        // Lock the key even when it is missing, so two first writes take turns.
        var current = await db.PersonSettings
            .FromSql($"SELECT * FROM PersonSettings WITH (UPDLOCK, HOLDLOCK) WHERE PersonId = {personId}")
            .SingleOrDefaultAsync();
        if (current is null)
            db.PersonSettings.Add(current = new PersonSettings { PersonId = personId, UpdatedAt = stamp.UpdatedAt, Data = data });
        else if (first)
            return Results.StatusCode(StatusCodes.Status412PreconditionFailed);
        else if ((stamp.UpdatedAt != current.UpdatedAt || !SentRecord.IsCopyOf(SyncKinds.Settings, current.Data, data))
            && SyncRules.Replaces(stamp, data, new RecordStamp(personId, current.UpdatedAt, null), current.Data))
        {
            current.UpdatedAt = stamp.UpdatedAt;
            current.Data = data;
        }

        await db.SaveChangesAsync();
        return Send(current.Data);
    }
}

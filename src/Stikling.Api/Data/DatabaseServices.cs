using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Diagnostics.HealthChecks;

namespace Stikling.Api.Data;

public static class DatabaseServices
{
    /// <summary>
    /// The database, for the API and the notification job alike. Azure SQL drops connections now and
    /// then for a moment, when it moves or scales the database, and EF Core tries again on its own then.
    /// Work in a transaction, and
    /// <c>ExecuteSqlAsync</c>, only get that through <see cref="StiklingDbContext.RetryingAsync{T}"/>.
    /// </summary>
    public static IServiceCollection AddStiklingDatabase(this IServiceCollection services) =>
        services.AddDbContext<StiklingDbContext>((provider, options) =>
            options.UseSqlServer(
                provider.GetRequiredService<IConfiguration>().GetConnectionString("Stikling")
                    ?? throw new InvalidOperationException("ConnectionStrings:Stikling is not set."),
                sql => sql.EnableRetryOnFailure(maxRetryCount: 5, maxRetryDelay: TimeSpan.FromSeconds(10), errorNumbersToAdd: null)));
}

/// <summary>
/// Whether the database answers, for <c>/health</c>. The answer is kept for <see cref="KeptFor"/>, and
/// only one check asks the database at a time, so health checks can't add up to load on a small
/// database. <c>/health/live</c> doesn't run it at all.
/// </summary>
public sealed class DatabaseHealthCheck(IServiceScopeFactory scopes, TimeProvider clock) : IHealthCheck
{
    public static readonly TimeSpan KeptFor = TimeSpan.FromSeconds(10);

    private sealed record Kept(HealthCheckResult Result, DateTimeOffset At);

    private volatile Kept? kept;
    private readonly SemaphoreSlim asking = new(1, 1);

    public async Task<HealthCheckResult> CheckHealthAsync(HealthCheckContext context, CancellationToken cancellationToken = default)
    {
        if (kept is { } fresh && clock.GetUtcNow() - fresh.At < KeptFor)
            return fresh.Result;

        await asking.WaitAsync(cancellationToken);
        try
        {
            // Another check may have asked while this one waited
            if (kept is { } now && clock.GetUtcNow() - now.At < KeptFor)
                return now.Result;

            HealthCheckResult result;
            try
            {
                await using var scope = scopes.CreateAsyncScope();
                var db = scope.ServiceProvider.GetRequiredService<StiklingDbContext>();
                result = await db.Database.CanConnectAsync(cancellationToken)
                    ? HealthCheckResult.Healthy()
                    : HealthCheckResult.Unhealthy("The database can't be reached.");
            }
            catch (Exception e) when (e is not OperationCanceledException)
            {
                result = HealthCheckResult.Unhealthy($"The database can't be reached ({e.GetType().Name}).");
            }

            kept = new Kept(result, clock.GetUtcNow());
            return result;
        }
        finally
        {
            asking.Release();
        }
    }
}

/// <summary>
/// What <c>/health</c> and <c>/health/live</c> answer: the status as plain text, as before, and the commit the
/// running API was built from in the <see cref="CommitHeader"/> header. The deploy waits until that header
/// names the commit it deployed, so it knows the new revision is the one answering.
/// </summary>
public static class HealthAnswer
{
    public const string CommitHeader = "X-Stikling-Commit";

    /// <summary>The commit from the build's SourceRevisionId, which the SDK adds after a + in the informational version. Empty for a local build without one.</summary>
    public static string Commit { get; } = CommitOf(
        typeof(HealthAnswer).Assembly
            .GetCustomAttributes(typeof(System.Reflection.AssemblyInformationalVersionAttribute), false)
            .OfType<System.Reflection.AssemblyInformationalVersionAttribute>()
            .FirstOrDefault()?.InformationalVersion);

    public static string CommitOf(string? informationalVersion)
    {
        var plus = informationalVersion?.IndexOf('+') ?? -1;
        return plus < 0 ? "" : informationalVersion![(plus + 1)..];
    }

    public static Task WriteAsync(HttpContext context, HealthReport report)
    {
        if (Commit.Length > 0)
            context.Response.Headers[CommitHeader] = Commit;
        context.Response.ContentType = "text/plain";
        return context.Response.WriteAsync(report.Status.ToString());
    }
}

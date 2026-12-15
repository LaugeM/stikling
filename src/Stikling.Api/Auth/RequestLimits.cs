using System.Globalization;
using System.Threading.RateLimiting;
using Microsoft.Extensions.Options;

namespace Stikling.Api.Auth;

/// <summary>The <c>RequestLimits</c> section of the configuration.</summary>
public sealed class RequestLimitOptions
{
    public const string Section = "RequestLimits";

    /// <summary>How many requests a signed-in person can send at once before they are slowed down.</summary>
    public int Burst { get; set; } = 1000;

    /// <summary>How many more requests they get each minute after that.</summary>
    public int PerMinute { get; set; } = 600;

    /// <summary>How many requests to the public share pages one address or person can send at once.</summary>
    public int PublicBurst { get; set; } = 300;

    /// <summary>How many more requests to the share pages that address gets each minute after that.</summary>
    public int PublicPerMinute { get; set; } = 300;

    /// <summary>How many requests to the plant facts one address or person can send at once. They ask other sites, so the limit is lower.</summary>
    public int FactsBurst { get; set; } = 30;

    /// <summary>How many more requests to the plant facts that address gets each minute after that.</summary>
    public int FactsPerMinute { get; set; } = 30;

    /// <summary>How many requests to a calendar link one address or person can send at once.</summary>
    public int CalendarBurst { get; set; } = 60;

    /// <summary>How many more requests to calendar links that address gets each minute after that.</summary>
    public int CalendarPerMinute { get; set; } = 60;

    /// <summary>How many requests to /invites/{token} one address or person can send at once.</summary>
    public int InviteBurst { get; set; } = 30;

    /// <summary>How many more of those that address gets each minute after that.</summary>
    public int InvitePerMinute { get; set; } = 30;

    /// <summary>How many downloads of their data one person can start at once. Each reads all of their photos.</summary>
    public int ExportBurst { get; set; } = 5;

    /// <summary>How many more downloads they get each minute after that.</summary>
    public int ExportPerMinute { get; set; } = 1;

    /// <summary>How many downloads of data the server writes at the same time, for everyone together.</summary>
    public int ExportConcurrent { get; set; } = 4;

    /// <summary>
    /// How many identifications one person can ask for at once. Above the daily limit, so the daily
    /// limit is what someone normally meets, with its own answer.
    /// </summary>
    public int IdentifyBurst { get; set; } = 20;

    /// <summary>How many more they get each minute after that.</summary>
    public int IdentifyPerMinute { get; set; } = 10;

    /// <summary>How many health checks one address can ask for at once. Each one asks the database.</summary>
    public int HealthBurst { get; set; } = 60;

    /// <summary>How many more health checks that address gets each minute after that.</summary>
    public int HealthPerMinute { get; set; } = 60;

    /// <summary>How many calls to /mcp one person can make at once. Each one reads the whole collection.</summary>
    public int McpBurst { get; set; } = 30;

    /// <summary>How many more calls to /mcp they get each minute after that.</summary>
    public int McpPerMinute { get; set; } = 30;
}

/// <summary>
/// Keeps one account or address from sending so much that the server slows down for everyone, or runs
/// up the bill until the cost stop takes it down. Two buckets are asked for each request, one after the
/// other, and both have to have room:
/// <list type="bullet">
/// <item>Each signed-in person has a bucket for everything they send, which refills a little at a time.
/// A first sync with a lot of photos can go past the burst, and the app then waits and carries on.
/// Requests without a sign-in aren't counted here, since most are turned away before they reach the database.</item>
/// <item>The paths that cost more than most have a bucket of their own for each person, or for each
/// address without a sign-in: the public share pages under /s, the plant facts (which ask other sites),
/// calendar links and invites (where a wrong token still reads the database), the data download, plant
/// identification, the connector at /mcp (which reads the whole collection) and the health check (which asks the database). Signing in doesn't get around these.</item>
/// </list>
/// The data download also has a limit on how many are written at the same time (<see cref="ExportPolicy"/>).
/// <c>/health/live</c> isn't limited, since it answers without touching anything.
/// </summary>
public static class RequestLimits
{
    /// <summary>The policy on <c>POST /me/export</c>: how many are written at once, for everyone together.</summary>
    public const string ExportPolicy = "export";

    public static IServiceCollection AddRequestLimits(this IServiceCollection services, IConfiguration config)
    {
        services.Configure<RequestLimitOptions>(config.GetSection(RequestLimitOptions.Section));
        services.AddRateLimiter(limiter =>
        {
            limiter.GlobalLimiter = PartitionedRateLimiter.CreateChained(
                PartitionedRateLimiter.Create<HttpContext, string>(context =>
                {
                    // The Clerk user id, or the test person's in Development
                    if (context.User.Identity is not { IsAuthenticated: true, Name: { } person })
                        return RateLimitPartition.GetNoLimiter("");

                    var options = OptionsOf(context);
                    return RateLimitPartition.GetTokenBucketLimiter(person, _ => Bucket(options.Burst, options.PerMinute));
                }),
                PartitionedRateLimiter.Create<HttpContext, string>(context =>
                {
                    if (PathOf(context) is not { } path)
                        return RateLimitPartition.GetNoLimiter("");

                    var options = OptionsOf(context);
                    var (burst, perMinute) = path switch
                    {
                        LimitedPath.Facts => (options.FactsBurst, options.FactsPerMinute),
                        LimitedPath.Calendar => (options.CalendarBurst, options.CalendarPerMinute),
                        LimitedPath.Invite => (options.InviteBurst, options.InvitePerMinute),
                        LimitedPath.Export => (options.ExportBurst, options.ExportPerMinute),
                        LimitedPath.Identify => (options.IdentifyBurst, options.IdentifyPerMinute),
                        LimitedPath.Health => (options.HealthBurst, options.HealthPerMinute),
                        LimitedPath.Mcp => (options.McpBurst, options.McpPerMinute),
                        _ => (options.PublicBurst, options.PublicPerMinute),
                    };

                    // A signed-in person has their own, and everyone else one per address, read from
                    // X-Forwarded-For behind the ingress
                    var who = context.User.Identity is { IsAuthenticated: true, Name: { } person }
                        ? "person:" + person
                        : "ip:" + (context.Connection.RemoteIpAddress?.ToString() ?? "unknown");
                    return RateLimitPartition.GetTokenBucketLimiter($"{path}:{who}", _ => Bucket(burst, perMinute));
                }));

            // Writing a ZIP of someone's photos keeps a connection to storage busy for a while
            limiter.AddPolicy(ExportPolicy, context =>
            {
                var options = OptionsOf(context);
                return RateLimitPartition.GetConcurrencyLimiter("export", _ => new ConcurrencyLimiterOptions
                {
                    PermitLimit = Math.Max(1, options.ExportConcurrent),
                    QueueLimit = 0,
                });
            });

            limiter.RejectionStatusCode = StatusCodes.Status429TooManyRequests;
            limiter.OnRejected = (rejected, _) =>
            {
                rejected.HttpContext.Response.Headers.RetryAfter =
                    (rejected.Lease.TryGetMetadata(MetadataName.RetryAfter, out var wait)
                        ? Math.Max(1, (int)Math.Ceiling(wait.TotalSeconds))
                        : 1).ToString(CultureInfo.InvariantCulture);
                return ValueTask.CompletedTask;
            };
        });
        return services;
    }

    private enum LimitedPath
    {
        Public,
        Facts,
        Calendar,
        Invite,
        Export,
        Identify,
        Health,
        Mcp,
    }

    private static RequestLimitOptions OptionsOf(HttpContext context) =>
        context.RequestServices.GetRequiredService<IOptions<RequestLimitOptions>>().Value;

    private static LimitedPath? PathOf(HttpContext context)
    {
        var path = context.Request.Path;
        if (path.StartsWithSegments("/s"))
            return LimitedPath.Public;
        if (path.StartsWithSegments("/plant-facts"))
            return LimitedPath.Facts;
        if (path.StartsWithSegments("/calendar"))
            return LimitedPath.Calendar;
        if (path.StartsWithSegments("/invites"))
            return LimitedPath.Invite;
        if (path.StartsWithSegments("/me/export"))
            return LimitedPath.Export;
        if (path.StartsWithSegments("/identify"))
            return LimitedPath.Identify;
        if (path.StartsWithSegments("/mcp"))
            return LimitedPath.Mcp;
        if (string.Equals(path.Value?.TrimEnd('/'), "/health", StringComparison.OrdinalIgnoreCase))
            return LimitedPath.Health;
        return null;
    }

    /// <summary>
    /// A bucket of <paramref name="burst"/> that gets <paramref name="perMinute"/> back each minute,
    /// one at a time when the rate allows. The partitioned limiter tops buckets up at most every
    /// 100 ms, so a faster rate gets more than one back each time. A whole number per second used to
    /// be worked out here, which turned 90 a minute into 60.
    /// </summary>
    public static TokenBucketRateLimiterOptions Bucket(int burst, int perMinute)
    {
        perMinute = Math.Max(1, perMinute);
        var period = TimeSpan.FromSeconds(Math.Max(0.1, 60.0 / perMinute));
        return new TokenBucketRateLimiterOptions
        {
            TokenLimit = Math.Max(1, burst),
            TokensPerPeriod = Math.Max(1, (int)Math.Round(perMinute * period.TotalSeconds / 60.0)),
            ReplenishmentPeriod = period,
            QueueLimit = 0,
        };
    }
}

using Sentry;
using Stikling.Api.Data;
using Stikling.Api.Reports;

namespace Stikling.Api.Notifications;

/// <summary>
/// <c>dotnet Stikling.Api.dll send-notifications</c>: the Container Apps job that sends the daily
/// notifications. It is a plain host with the database, error reports and the sender, and no web
/// server. It runs once and exits, with 0, or 1 on an error nobody planned for. It never applies
/// migrations, since the API does that when it starts.
/// </summary>
public static class NotificationJob
{
    public const string Command = "send-notifications";

    public static async Task<int> RunAsync(string[] args)
    {
        var builder = Host.CreateApplicationBuilder(args);

        // The same reports as the API sends: scrubbed, and in the environment the host runs in. The
        // logging integration only passes errors on to the SDK, so the SDK is started here, and it
        // stays open until the job returns so the report of a failure is sent before the job exits.
        using var sentry = SentrySdk.Init(options => ErrorReporting.ConfigureShared(options, builder.Configuration, builder.Environment));
        builder.Logging.AddSentry();

        builder.Services.AddStiklingDatabase();
        builder.Services.AddSingleton(TimeProvider.System);
        builder.Services.Configure<NotificationOptions>(builder.Configuration.GetSection(NotificationOptions.Section));
        builder.Services.AddWebPush();
        builder.Services.AddScoped<NotificationSender>();

        using var host = builder.Build();
        try
        {
            await using var scope = host.Services.CreateAsyncScope();
            await scope.ServiceProvider.GetRequiredService<NotificationSender>().RunAsync(CancellationToken.None);
            return 0;
        }
        catch (Exception e)
        {
            // The exception is kept for the report, which ErrorReporting scrubs of its message
            host.Services.GetRequiredService<ILoggerFactory>().CreateLogger(nameof(NotificationJob))
                .LogError(e, "The notification job failed ({Error}).", e.GetType().Name);
            return 1;
        }
    }
}

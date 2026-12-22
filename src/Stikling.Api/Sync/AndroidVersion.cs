using System.Globalization;

namespace Stikling.Api.Sync;

public static class AndroidVersion
{
    /// <summary>The Android app's version code. The web app updates itself and doesn't send it.</summary>
    public const string Header = "X-Stikling-Android";

    /// <summary>The lowest version code the API still takes. 0, or no setting, takes every version.</summary>
    public const string Minimum = "Android:MinimumVersion";

    /// <summary>
    /// Answers 426 to an Android app older than <see cref="Minimum"/>, before anything is read or
    /// saved. The app keeps its changes and sends them after an update. A caller that sends no
    /// version, or one that isn't a number, is let through.
    /// </summary>
    public static IApplicationBuilder UseAndroidMinimumVersion(this IApplicationBuilder app)
    {
        var minimum = app.ApplicationServices.GetRequiredService<IConfiguration>().GetValue(Minimum, 0L);
        return app.Use(async (context, next) =>
        {
            if (long.TryParse(context.Request.Headers[Header], NumberStyles.None, CultureInfo.InvariantCulture, out var version)
                && version < minimum)
            {
                await Results.Problem("This version of the app is too old to sync. Update the app.",
                    statusCode: StatusCodes.Status426UpgradeRequired).ExecuteAsync(context);
                return;
            }

            await next(context);
        });
    }
}

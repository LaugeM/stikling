using System.Reflection;
using System.Runtime.CompilerServices;
using Microsoft.AspNetCore.Components.WebAssembly.Hosting;
using Microsoft.Extensions.Logging;
using Sentry;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class SentrySetupTests
{
    [Fact]
    public void LogsReachSentryOnlyAsErrorsAndBreadcrumbs()
    {
        var options = new SentryBlazorOptions();

        SentrySetup.Configure(options, "https://key@o0.ingest.sentry.io/0");

        Assert.Equal("https://key@o0.ingest.sentry.io/0", options.Dsn);
        Assert.Equal("production", options.Environment);
        Assert.False(options.SendDefaultPii);
        Assert.Equal(LogLevel.Error, options.MinimumEventLevel);
        Assert.Equal(LogLevel.Warning, options.MinimumBreadcrumbLevel);
        Assert.False(options.EnableLogs);
        Assert.Null(BeforeSendLog(options)((SentryLog)RuntimeHelpers.GetUninitializedObject(typeof(SentryLog))));
    }

    [Fact]
    public void NoAddressTurnsTheReportsOff()
    {
        var options = new SentryBlazorOptions();

        SentrySetup.Configure(options, null);

        Assert.Equal(string.Empty, options.Dsn);
    }

    // Sentry keeps the callback to itself, so it is found by its type
    private static Func<SentryLog, SentryLog?> BeforeSendLog(SentryOptions options)
    {
        const BindingFlags flags = BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public | BindingFlags.DeclaredOnly;
        for (var type = options.GetType(); type is not null; type = type.BaseType)
        {
            var value = type.GetFields(flags).Where(f => f.FieldType == typeof(Func<SentryLog, SentryLog?>)).Select(f => f.GetValue(options))
                .Concat(type.GetProperties(flags).Where(p => p.PropertyType == typeof(Func<SentryLog, SentryLog?>) && p.GetIndexParameters().Length == 0).Select(p => p.GetValue(options)))
                .OfType<Func<SentryLog, SentryLog?>>().FirstOrDefault();
            if (value is not null)
                return value;
        }

        throw new InvalidOperationException("No callback for structured logs is set.");
    }
}

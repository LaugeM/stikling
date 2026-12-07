using System.Reflection;
using System.Runtime.CompilerServices;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Hosting.Internal;
using Sentry;
using Sentry.AspNetCore;
using Sentry.Extensibility;
using Sentry.Protocol;
using Stikling.Api.Reports;

namespace Stikling.Api.Tests;

public class ErrorReportingTests
{
    [Fact]
    public void Reports_hold_no_user_headers_cookies_or_query()
    {
        var e = new SentryEvent
        {
            User = new SentryUser { Id = "person", Email = "a@example.com", IpAddress = "203.0.113.5" },
            Request = new SentryRequest
            {
                Url = "https://api.stikling.app/collections/1?token=secret#x",
                QueryString = "token=secret",
                Cookies = "session=abc",
            },
        };
        e.Request.Headers["Authorization"] = "Bearer secret";
        e.Request.Env["REMOTE_ADDR"] = "203.0.113.5";

        var scrubbed = ErrorReporting.Scrub(e, new SentryHint());

        Assert.NotNull(scrubbed);
        Assert.Null(scrubbed.User.Id);
        Assert.Null(scrubbed.User.Email);
        Assert.Null(scrubbed.User.IpAddress);
        Assert.Equal("https://api.stikling.app/collections/1", scrubbed.Request.Url);
        Assert.True(string.IsNullOrEmpty(scrubbed.Request.QueryString));
        Assert.True(string.IsNullOrEmpty(scrubbed.Request.Cookies));
        Assert.Empty(scrubbed.Request.Headers);
        Assert.False(scrubbed.Request.Env.ContainsKey("REMOTE_ADDR"));
    }

    [Fact]
    public void A_calendar_links_token_never_reaches_a_report()
    {
        var e = new SentryEvent
        {
            Request = new SentryRequest { Url = "https://api.stikling.app/calendar/AbC123_-secrettokenvalue.ics?x=1" },
        };

        var scrubbed = ErrorReporting.Scrub(e, new SentryHint());

        Assert.Equal("https://api.stikling.app/calendar/[token]", scrubbed!.Request.Url);
    }

    [Fact]
    public void Reports_keep_the_kind_of_error_but_not_its_message()
    {
        var e = new SentryEvent
        {
            SentryExceptions = [new SentryException { Type = "System.InvalidOperationException", Value = "Mum's flat still has something in it." }],
            Message = new SentryMessage { Message = "Removing {Place} failed", Formatted = "Removing Mum's flat failed" },
        };

        var scrubbed = ErrorReporting.Scrub(e, new SentryHint());

        var exception = Assert.Single(scrubbed!.SentryExceptions!);
        Assert.Equal("System.InvalidOperationException", exception.Type);
        Assert.Null(exception.Value);
        Assert.Equal("Removing {Place} failed", scrubbed.Message!.Message);
        Assert.Null(scrubbed.Message.Formatted);
    }

    [Fact]
    public void The_options_send_no_structured_logs_and_keep_the_scrubbing()
    {
        var configuration = new ConfigurationBuilder()
            .AddInMemoryCollection(new Dictionary<string, string?> { ["Sentry:Dsn"] = "https://key@o0.ingest.sentry.io/0" })
            .Build();
        var options = new SentryAspNetCoreOptions();

        ErrorReporting.Configure(options, configuration, new HostingEnvironment { EnvironmentName = "Production" });

        Assert.Equal("https://key@o0.ingest.sentry.io/0", options.Dsn);
        Assert.Equal("production", options.Environment);
        Assert.False(options.SendDefaultPii);
        Assert.False(options.EnableLogs);
        Assert.Equal(RequestSize.None, options.MaxRequestBodySize);
        Assert.Null(BeforeSendLog(options)(SomeLog()));

        var e = new SentryEvent { User = new SentryUser { Email = "a@example.com" } };
        Assert.Null(ErrorReporting.Scrub(e, new SentryHint())!.User.Email);
    }

    [Fact]
    public void No_address_turns_the_reports_off()
    {
        var options = new SentryAspNetCoreOptions();

        ErrorReporting.ConfigureShared(options, new ConfigurationBuilder().Build(), new HostingEnvironment { EnvironmentName = "Development" });

        Assert.Equal(string.Empty, options.Dsn);
        Assert.Equal("development", options.Environment);
        Assert.Null(BeforeSendLog(options)(SomeLog()));
    }

    // Sentry keeps the callback to itself, so it is found by its type
    internal static Func<SentryLog, SentryLog?> BeforeSendLog(SentryOptions options)
    {
        const BindingFlags flags = BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public;
        for (var type = options.GetType(); type is not null; type = type.BaseType)
        {
            var value = type.GetFields(flags | BindingFlags.DeclaredOnly).Where(f => f.FieldType == typeof(Func<SentryLog, SentryLog?>)).Select(f => f.GetValue(options))
                .Concat(type.GetProperties(flags | BindingFlags.DeclaredOnly).Where(p => p.PropertyType == typeof(Func<SentryLog, SentryLog?>) && p.GetIndexParameters().Length == 0).Select(p => p.GetValue(options)))
                .OfType<Func<SentryLog, SentryLog?>>().FirstOrDefault();
            if (value is not null)
                return value;
        }

        throw new InvalidOperationException("No callback for structured logs is set.");
    }

    internal static SentryLog SomeLog() => (SentryLog)RuntimeHelpers.GetUninitializedObject(typeof(SentryLog));
}

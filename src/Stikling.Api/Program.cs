using System.Globalization;
using System.Text.Encodings.Web;
using System.Text.Json.Serialization;
using System.Text.Unicode;
using Microsoft.AspNetCore.HttpOverrides;
using Azure.Identity;
using Azure.Storage.Blobs;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Auth;
using Stikling.Api.Calendar;
using Stikling.Api.Collections;
using Stikling.Api.Data;
using Stikling.Api.Identification;
using Stikling.Api.Mcp;
using Stikling.Api.Notifications;
using Stikling.Api.People;
using Stikling.Api.PlantFacts;
using Stikling.Api.Files;
using Stikling.Api.Photos;
using Stikling.Api.Sharing;
using Stikling.Api.Sync;

// The share pages and notifications are English, whatever culture the machine runs with. Without this
// the text comes from the Danish resources on a Danish machine, and dates are formatted the Danish way.
CultureInfo.DefaultThreadCurrentCulture = CultureInfo.DefaultThreadCurrentUICulture = new CultureInfo("en");
CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = new CultureInfo("en");

// The Container Apps job that sends the daily notifications. It is the same image with this argument,
// and runs as a plain host instead of the web app.
if (args.Contains(NotificationJob.Command))
    return await NotificationJob.RunAsync(args);

var builder = WebApplication.CreateBuilder(args);

builder.Services.AddStiklingDatabase();

builder.Services.AddSingleton(services =>
{
    var photos = services.GetRequiredService<IConfiguration>().GetConnectionString("Photos")
        ?? throw new InvalidOperationException("ConnectionStrings:Photos is not set.");

    // Hosted, it's the storage account's address, and the API signs in with its managed identity.
    // Locally it's Azurite's connection string.
    return Uri.TryCreate(photos, UriKind.Absolute, out var address) && address.Scheme == Uri.UriSchemeHttps
        ? new BlobServiceClient(address, new DefaultAzureCredential())
        : new BlobServiceClient(photos);
});
builder.Services.AddSingleton<PhotoStorage>();
builder.Services.AddSingleton<FileStorage>();
builder.Services.Configure<PhotoOptions>(builder.Configuration.GetSection("Photos"));

builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AddHttpContextAccessor();
builder.Services.AddScoped<CurrentPerson>();
builder.Services.AddSingleton<InviteTokens>();

builder.Services.AddClerkAuthentication();
builder.Services.AddTestSignIn();
builder.Services.AddMcpAccess();
builder.Services.AddStiklingMcp(builder.Configuration);
builder.Services.AddCollectionAuthorization();
builder.Services.AddRequestLimits(builder.Configuration);
// Every entry says how much room it takes (Size), and the cache stops at this many, so anonymous
// requests that fill it can't grow the server's memory without end
builder.Services.AddMemoryCache(cache => cache.SizeLimit = 10_000);
builder.Services.Configure<ShareOptions>(builder.Configuration.GetSection(ShareOptions.Section));
builder.Services.Configure<NotificationOptions>(builder.Configuration.GetSection(NotificationOptions.Section));
builder.Services.AddWebPush();
builder.Services.AddIdentification(builder.Configuration);

// The plant facts card: Wikipedia, and Trefle when a token is set. Neither client logs its requests,
// since Trefle's token is in its address, and both give up after 10 seconds.
builder.Services.Configure<PlantFactsOptions>(builder.Configuration.GetSection(PlantFactsOptions.Section));
builder.Services.AddHttpClient<IWikipediaSource, WikipediaSource>(client =>
{
    client.Timeout = TimeSpan.FromSeconds(10);
    client.DefaultRequestHeaders.UserAgent.ParseAdd(WikipediaSource.UserAgent);
}).RemoveAllLoggers();
builder.Services.AddHttpClient<ITrefleSource, TrefleSource>(client => client.Timeout = TimeSpan.FromSeconds(10)).RemoveAllLoggers();
builder.Services.AddSingleton<PlantFactsService>();

// Writes the HTML of the share pages. Text is encoded as HTML, but letters like ø and · are left as
// they are instead of numbered references.
builder.Services.AddRazorComponents();
builder.Services.AddWebEncoders(encoders => encoders.TextEncoderSettings = new TextEncoderSettings(UnicodeRanges.All));

var appOrigins = new AppOrigins { Origins = AppOrigins.From(builder.Configuration) };
builder.Services.AddCors(cors => cors.AddDefaultPolicy(policy => policy
    .SetIsOriginAllowed(appOrigins.Allows)
    .AllowAnyHeader()
    .AllowAnyMethod()
    // The app is on another origin, and reads how long to wait after a 429
    .WithExposedHeaders("Retry-After")));

builder.Services.AddAnswerCompression();
builder.Services.AddSingleton<DatabaseHealthCheck>();
builder.Services.AddHealthChecks().AddCheck<DatabaseHealthCheck>("database");
builder.Services.AddProblemDetails();
builder.Services.AddOpenApi();
builder.Services.AddHsts(hsts => hsts.MaxAge = TimeSpan.FromDays(365));
builder.Services.ConfigureHttpJsonOptions(json =>
    json.SerializerOptions.Converters.Add(new JsonStringEnumConverter()));

var app = builder.Build();

if (app.Environment.IsDevelopment())
    app.MapOpenApi();

// The invite key is read first, so the API stops here when it is missing, before the database is touched
var inviteTokens = app.Services.GetRequiredService<InviteTokens>();

// The database is created and kept up to date on start, locally and hosted. The hosted API runs
// as one copy at most, and EF Core holds a lock while it migrates in any case. The tests migrate
// on their own.
if (app.Configuration.GetValue("Database:MigrateOnStart", true))
{
    await using var scope = app.Services.CreateAsyncScope();
    await DatabaseStartup.MigrateAsync(
        scope.ServiceProvider.GetRequiredService<StiklingDbContext>(), inviteTokens, app.Services.GetRequiredService<TimeProvider>());
}

// The client's address is in X-Forwarded-For, added by the Container Apps ingress, which is the only
// way in. The public pages are limited by it, so it has to be read first. With one proxy in front, only
// the last address is taken, which is the one the ingress saw and not one a caller made up.
// X-Forwarded-Proto says the caller came in over HTTPS, which HSTS below goes by.
var forwarded = new ForwardedHeadersOptions { ForwardedHeaders = ForwardedHeaders.XForwardedFor | ForwardedHeaders.XForwardedProto, ForwardLimit = 1 };
forwarded.KnownIPNetworks.Clear();
forwarded.KnownProxies.Clear();
app.UseForwardedHeaders(forwarded);

// The ingress only takes HTTPS already. HSTS also tells browsers never to try plain HTTP, so nobody
// on the way can answer for the API. It is left out locally, where the API runs on plain HTTP.
if (!app.Environment.IsDevelopment())
    app.UseHsts();

// A response is only ever read as the type it says it is, so a file can't be taken for a page. It is set as the
// response starts, since the exception handler below clears the headers before it writes a 500 or 410.
app.Use((context, next) =>
{
    context.Response.OnStarting(() =>
    {
        context.Response.Headers.XContentTypeOptions = "nosniff";
        return Task.CompletedTask;
    });
    return next(context);
});

// Outside everything that writes an answer, so all of them can be compressed
app.UseResponseCompression();

// Anything that goes wrong answers 500 with no details
app.UseExceptionHandler(new ExceptionHandlerOptions
{
    StatusCodeSelector = _ => StatusCodes.Status500InternalServerError,
});

// A deleted account answers 410 Gone. It is an answer, not an error, so it is caught here before the
// exception handler would log it as one
app.Use(async (context, next) =>
{
    try
    {
        await next(context);
    }
    catch (AccountDeletedException) when (!context.Response.HasStarted)
    {
        context.Response.Clear();
        await Results.Problem("This account has been deleted.", statusCode: StatusCodes.Status410Gone).ExecuteAsync(context);
    }
});

app.UseAndroidMinimumVersion();

// The share host serves its pages from the root, and the routes are under /s. This has to run before
// routing picks the endpoint, and routing is started here instead of by default to make sure it does.
app.UseShareHost();
app.UseRouting();

app.UseCors();
app.UseAuthentication();
app.UseAuthorization();
app.UseRateLimiter();
app.UseJsonBodyLimits();

// /health asks the database (kept for a few seconds, and limited per address), which is what the deploy
// waits for. /health/live only says the API is running, and asks nothing. Both name the commit in a header.
app.MapHealthChecks("/health", new Microsoft.AspNetCore.Diagnostics.HealthChecks.HealthCheckOptions { ResponseWriter = HealthAnswer.WriteAsync });
app.MapHealthChecks("/health/live", new Microsoft.AspNetCore.Diagnostics.HealthChecks.HealthCheckOptions { Predicate = _ => false, ResponseWriter = HealthAnswer.WriteAsync });
app.MapMe();
app.MapExport();
app.MapSettings();
app.MapCollections();
app.MapInvites();
app.MapRecords();
app.MapPhotos();
app.MapFiles();
app.MapShareLinks();
app.MapPublicPageSettings();
app.MapSharePages();
app.MapNotifications();
app.MapCalendar();
app.MapPlantFacts();
app.MapIdentification();
app.MapStiklingMcp();

app.Run();
return 0;

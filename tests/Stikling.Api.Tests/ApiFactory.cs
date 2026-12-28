using System.Buffers.Text;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;
using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Data.SqlClient;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Protocols;
using Microsoft.IdentityModel.Protocols.OpenIdConnect;
using Microsoft.IdentityModel.Tokens;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Stikling.Api.Auth;
using Stikling.Api.Collections;
using Stikling.Api.Data;
using Stikling.Api.Identification;
using Stikling.Api.Notifications;
using Stikling.Api.PlantFacts;
using Testcontainers.Azurite;
using Testcontainers.MsSql;

namespace Stikling.Api.Tests;

/// <summary>
/// Runs the API against a real SQL Server and Azurite in Docker. Tokens are signed with a key made here
/// instead of Clerk's, and everything else about checking them is the same as in production.
/// </summary>
public sealed class ApiFactory : WebApplicationFactory<Program>, IAsyncLifetime
{
    public const string Issuer = "https://clerk.stikling.test";
    public const string AppOrigin = "http://localhost:5170";
    public const string ShareBaseUrl = "https://share.stikling.test";
    public const string PlantNetKey = "test-plantnet-key-9f3a";

    /// <summary>The address /mcp is set up with in the tests, which an access token's audience has to name.</summary>
    public const string McpResource = "http://localhost/mcp";

    /// <summary>The client id of the Android app's OAuth application in the tests.</summary>
    public const string AndroidClientId = "test-android-client";

    /// <summary>Clerk user ids on the connector's allow list.</summary>
    public const string McpPilot = "user_mcp_pilot_1";

    public const string McpPilot2 = "user_mcp_pilot_2";

    /// <summary>A third, only for the test of the daily limit on writes.</summary>
    public const string McpPilot3 = "user_mcp_pilot_3";

    /// <summary>The key invite tokens are encrypted with in the tests: 32 bytes as base64.</summary>
    public const string InviteTokenKey = "dGVzdC1pbnZpdGUtdG9rZW4ta2V5LXN0aWtsaW5nLTE=";

    public static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web)
    {
        Converters = { new JsonStringEnumConverter() },
    };

    /// <summary>The photo space each collection gets in the tests, small enough to fill.</summary>
    public const long PhotoLimit = 64 * 1024;

    private static readonly SemaphoreSlim ContainersLock = new(1, 1);
    private static SharedContainers? Shared;

    private sealed class SharedContainers(MsSqlContainer sql, AzuriteContainer storage)
    {
        public string SqlConnectionString { get; } = sql.GetConnectionString();
        public string StorageConnectionString { get; } = storage.GetConnectionString();
    }

    private static async Task<SharedContainers> EnsureContainersAsync()
    {
        if (Shared is not null)
            return Shared;

        await ContainersLock.WaitAsync();
        try
        {
            if (Shared is not null)
                return Shared;

            var sql = new MsSqlBuilder("mcr.microsoft.com/mssql/server:2022-latest").Build();
            var storage = new AzuriteBuilder("mcr.microsoft.com/azure-storage/azurite")
                .WithCommand("--skipApiVersionCheck")
                .Build();
            try
            {
                await Task.WhenAll(sql.StartAsync(), storage.StartAsync());
            }
            catch
            {
                await sql.DisposeAsync();
                await storage.DisposeAsync();
                throw;
            }

            Shared = new SharedContainers(sql, storage);
            return Shared;
        }
        finally
        {
            ContainersLock.Release();
        }
    }

    private string? _sqlConnectionString;
    private string? _storageConnectionString;

    /// <summary>The VAPID key pair the API is set up with: the public point and the private value, as base64url.</summary>
    public static readonly (string Public, string Private) Vapid = MakeVapidKeys();

    /// <summary>Stands in for the push services, and records what the API sent.</summary>
    public FakePushSender Push { get; } = new();

    /// <summary>Stand in for Wikipedia and Trefle, which the plant facts ask.</summary>
    public FakeWikipedia Wikipedia { get; } = new();

    public FakeTrefle Trefle { get; } = new();

    /// <summary>Stands in for Pl@ntNet, and records what the API asked it.</summary>
    public FakePlantIdentifier Identifier { get; } = new();

    private static (string, string) MakeVapidKeys()
    {
        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var parameters = key.ExportParameters(true);
        var point = new byte[] { 0x04 }.Concat(parameters.Q.X!).Concat(parameters.Q.Y!).ToArray();
        return (Base64Url.EncodeToString(point), Base64Url.EncodeToString(parameters.D!));
    }

    public SecurityKey SigningKey { get; } = new RsaSecurityKey(RSA.Create(2048)) { KeyId = "test" };

    public async Task InitializeAsync()
    {
        var containers = await EnsureContainersAsync();
        _sqlConnectionString = new SqlConnectionStringBuilder(containers.SqlConnectionString)
        {
            InitialCatalog = $"stikling_test_{Guid.NewGuid():N}",
        }.ConnectionString;
        _storageConnectionString = containers.StorageConnectionString;

        await using var scope = Services.CreateAsyncScope();
        await DatabaseStartup.MigrateAsync(
            scope.ServiceProvider.GetRequiredService<StiklingDbContext>(),
            scope.ServiceProvider.GetRequiredService<InviteTokens>(),
            TimeProvider.System);
    }

    async Task IAsyncLifetime.DisposeAsync()
    {
        await DisposeAsync();
    }

    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        builder.UseEnvironment("Testing");
        foreach (var (key, value) in Settings)
            builder.UseSetting(key, value);

        builder.ConfigureTestServices(services =>
        {
            services.RemoveAll<IPushSender>();
            services.AddSingleton<IPushSender>(Push);
            services.RemoveAll<IWikipediaSource>();
            services.AddSingleton<IWikipediaSource>(Wikipedia);
            services.RemoveAll<ITrefleSource>();
            services.AddSingleton<ITrefleSource>(Trefle);
            services.RemoveAll<IPlantIdentifier>();
            services.AddSingleton<IPlantIdentifier>(Identifier);
            // Clerk's three schemes: the web app's session tokens, the Android app's access tokens and the ones for /mcp
            foreach (var scheme in new[] { JwtBearerDefaults.AuthenticationScheme, ClerkAuthentication.AppScheme, ClerkAuthentication.McpScheme })
            {
                services.PostConfigure<JwtBearerOptions>(scheme, jwt =>
                {
                    // Stands in for the OpenID configuration the API would fetch from Clerk
                    var configuration = new OpenIdConnectConfiguration { Issuer = Issuer };
                    configuration.SigningKeys.Add(SigningKey);
                    jwt.Configuration = configuration;
                    jwt.ConfigurationManager = new StaticConfigurationManager<OpenIdConnectConfiguration>(configuration);
                });
            }
        });
    }

    private Dictionary<string, string?> Settings => new()
    {
        ["Database:MigrateOnStart"] = "false",
        ["ConnectionStrings:Stikling"] = _sqlConnectionString ?? throw new InvalidOperationException("ApiFactory has not been initialized."),
        ["ConnectionStrings:Photos"] = _storageConnectionString ?? throw new InvalidOperationException("ApiFactory has not been initialized."),
        ["Photos:MaxBytesPerCollection"] = PhotoLimit.ToString(),
        ["Clerk:Authority"] = Issuer,
        ["Clerk:AndroidClientId"] = AndroidClientId,
        ["AppOrigins:0"] = AppOrigin,
        ["Share:BaseUrl"] = ShareBaseUrl,
        ["Share:SitemapCacheMinutes"] = "0",
        ["Notifications:VapidPublicKey"] = Vapid.Public,
        ["Notifications:VapidPrivateKey"] = Vapid.Private,
        ["Identification:PlantNetApiKey"] = PlantNetKey,
        [InviteTokens.KeySetting] = InviteTokenKey,
        ["Mcp:Enabled"] = "true",
        ["Mcp:Resource"] = McpResource,
        ["Mcp:AllowedPeople:0"] = McpPilot,
        ["Mcp:AllowedPeople:1"] = McpPilot2,
        ["Mcp:AllowedPeople:2"] = McpPilot3,
    };

    /// <summary>
    /// The same API in another environment, which also reads that environment's settings file,
    /// like appsettings.Development.json. The settings above and <paramref name="settings"/> still
    /// win over the file.
    /// </summary>
    public WebApplicationFactory<Program> InEnvironment(string environment, Dictionary<string, string?>? settings = null) =>
        WithWebHostBuilder(builder =>
        {
            builder.UseEnvironment(environment);
            builder.ConfigureAppConfiguration(config => config
                .AddInMemoryCollection(Settings)
                .AddInMemoryCollection(settings ?? []));
        });

    /// <summary>A session token shaped like Clerk's, valid unless a parameter says otherwise.</summary>
    public string TokenFor(
        string clerkUserId,
        string? authorizedParty = AppOrigin,
        string issuer = Issuer,
        DateTime? expires = null,
        SecurityKey? signingKey = null)
    {
        var claims = new Dictionary<string, object> { ["sub"] = clerkUserId };
        if (authorizedParty is not null)
            claims["azp"] = authorizedParty;

        var expiresAt = expires ?? DateTime.UtcNow.AddMinutes(1);
        return new JsonWebTokenHandler().CreateToken(new SecurityTokenDescriptor
        {
            Issuer = issuer,
            Claims = claims,
            IssuedAt = expiresAt.AddMinutes(-1),
            NotBefore = expiresAt.AddMinutes(-1),
            Expires = expiresAt,
            SigningCredentials = new SigningCredentials(signingKey ?? SigningKey, SecurityAlgorithms.RsaSha256),
        });
    }

    /// <summary>
    /// An OAuth access token like the ones Clerk issues to ChatGPT or Claude for /mcp: typ at+jwt, an
    /// audience and scopes, and no azp.
    /// </summary>
    public string McpTokenFor(
        string clerkUserId,
        string? scope = "plants:read care:append",
        string audience = McpResource,
        string type = "at+jwt")
    {
        var claims = new Dictionary<string, object> { ["sub"] = clerkUserId };
        if (scope is not null)
            claims["scope"] = scope;

        var now = DateTime.UtcNow;
        return new JsonWebTokenHandler().CreateToken(new SecurityTokenDescriptor
        {
            Issuer = Issuer,
            Audience = audience,
            TokenType = type,
            Claims = claims,
            IssuedAt = now.AddMinutes(-1),
            NotBefore = now.AddMinutes(-1),
            Expires = now.AddMinutes(5),
            SigningCredentials = new SigningCredentials(SigningKey, SecurityAlgorithms.RsaSha256),
        });
    }

    /// <summary>
    /// An OAuth access token like the ones Clerk issues to the Android app: typ at+jwt, the app's audience
    /// and its client id, and no azp. A null client id leaves the claim out.
    /// </summary>
    public string AppTokenFor(
        string clerkUserId,
        string? clientId = AndroidClientId,
        string audience = ClerkAuthentication.AppAudience,
        string type = "at+jwt")
    {
        var claims = new Dictionary<string, object> { ["sub"] = clerkUserId, ["scope"] = "openid profile email offline_access" };
        if (clientId is not null)
            claims["client_id"] = clientId;

        var now = DateTime.UtcNow;
        return new JsonWebTokenHandler().CreateToken(new SecurityTokenDescriptor
        {
            Issuer = Issuer,
            Audience = audience,
            TokenType = type,
            Claims = claims,
            IssuedAt = now.AddMinutes(-1),
            NotBefore = now.AddMinutes(-1),
            Expires = now.AddMinutes(5),
            SigningCredentials = new SigningCredentials(SigningKey, SecurityAlgorithms.RsaSha256),
        });
    }

    public HttpClient ClientFor(string clerkUserId)
    {
        var client = CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", TokenFor(clerkUserId));
        return client;
    }

    public static string NewClerkUserId() => $"user_{Guid.NewGuid():N}";

    /// <summary>Runs the test in a database of its own on the same server, which is dropped afterwards.</summary>
    public async Task InEmptyDatabaseAsync(Func<StiklingDbContext, Task> test)
    {
        var connection = new SqlConnectionStringBuilder(_sqlConnectionString)
        {
            InitialCatalog = $"migration_{Guid.NewGuid():N}",
        };
        await using var db = new StiklingDbContext(new DbContextOptionsBuilder<StiklingDbContext>().UseSqlServer(connection.ConnectionString).Options);
        try
        {
            await test(db);
        }
        finally
        {
            await db.Database.EnsureDeletedAsync();
        }
    }

    public async Task WithDbAsync(Func<StiklingDbContext, Task> action)
    {
        await using var scope = Services.CreateAsyncScope();
        await action(scope.ServiceProvider.GetRequiredService<StiklingDbContext>());
    }
}

[CollectionDefinition(Name)]
public class ApiCollection : ICollectionFixture<ApiFactory>
{
    public const string Name = "Api";
    public const string Sync = "ApiSync";
    public const string Sharing = "ApiSharing";
    public const string People = "ApiPeople";
    public const string Notifications = "ApiNotifications";
    public const string Access = "ApiAccess";
}

[CollectionDefinition(ApiCollection.Sync)]
public class ApiSyncCollection : ICollectionFixture<ApiFactory>;

[CollectionDefinition(ApiCollection.Sharing)]
public class ApiSharingCollection : ICollectionFixture<ApiFactory>;

[CollectionDefinition(ApiCollection.People)]
public class ApiPeopleCollection : ICollectionFixture<ApiFactory>;

[CollectionDefinition(ApiCollection.Notifications)]
public class ApiNotificationsCollection : ICollectionFixture<ApiFactory>;

[CollectionDefinition(ApiCollection.Access)]
public class ApiAccessCollection : ICollectionFixture<ApiFactory>;

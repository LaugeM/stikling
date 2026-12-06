using System.Net;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Options;
using Stikling.Api.Notifications;

namespace Stikling.Api.Tests;

/// <summary>What keeps Web Push from reaching into the server's own network, and what it logs. No Docker needed.</summary>
public class PushEndpointTests
{
    [Theory]
    [InlineData("https://fcm.googleapis.com/fcm/send/abc", true)]
    [InlineData("https://updates.push.services.mozilla.com/wpush/v2/abc", true)]
    [InlineData("https://web.push.apple.com/abc", true)]
    [InlineData("https://push.example.test/send/abc", true)]
    [InlineData("http://fcm.googleapis.com/fcm/send/abc", false)]
    [InlineData("https://127.0.0.1/abc", false)]
    [InlineData("https://169.254.169.254/latest/meta-data", false)]
    [InlineData("https://[::1]/abc", false)]
    [InlineData("https://10.0.0.5/abc", false)]
    [InlineData("https://localhost/abc", false)]
    [InlineData("https://api.localhost/abc", false)]
    [InlineData("https://printer.local/abc", false)]
    [InlineData("https://metadata.internal/abc", false)]
    [InlineData("https://fcm.googleapis.com:8443/abc", false)]
    [InlineData("https://user:secret@fcm.googleapis.com/abc", false)]
    [InlineData("https://intranet/abc", false)]
    [InlineData("not an address", false)]
    public void Only_https_addresses_of_named_public_hosts_are_kept(string endpoint, bool allowed) =>
        Assert.Equal(allowed, PushEndpoints.IsAllowed(endpoint));

    [Theory]
    [InlineData("8.8.8.8", true)]
    [InlineData("142.250.74.110", true)]
    [InlineData("2a00:1450:400f:80d::200a", true)]
    [InlineData("127.0.0.1", false)]
    [InlineData("10.1.2.3", false)]
    [InlineData("172.16.0.1", false)]
    [InlineData("172.31.255.255", false)]
    [InlineData("192.168.1.1", false)]
    [InlineData("169.254.169.254", false)]
    [InlineData("100.64.0.1", false)]
    [InlineData("0.0.0.0", false)]
    [InlineData("224.0.0.1", false)]
    [InlineData("255.255.255.255", false)]
    [InlineData("::1", false)]
    [InlineData("::", false)]
    [InlineData("fe80::1", false)]
    [InlineData("fd00::1", false)]
    [InlineData("ff02::1", false)]
    [InlineData("::ffff:169.254.169.254", false)]
    [InlineData("::ffff:127.0.0.1", false)]
    [InlineData("::ffff:8.8.8.8", true)]
    [InlineData("2002:a9fe:a9fe::1", false)]
    [InlineData("64:ff9b::a9fe:a9fe", false)]
    [InlineData("2001:db8::1", false)]
    public void Only_public_addresses_are_connected_to(string address, bool isPublic) =>
        Assert.Equal(isPublic, PushEndpoints.IsPublic(IPAddress.Parse(address)));

    [Theory]
    [InlineData("https://127.0.0.1:9/")]
    [InlineData("https://169.254.169.254/latest/meta-data")]
    [InlineData("https://localhost:9/")]
    public async Task The_push_client_never_connects_to_a_private_address(string address)
    {
        using var client = new HttpClient(PushEndpoints.CreateHandler());

        var error = await Assert.ThrowsAsync<HttpRequestException>(() => client.GetAsync(address));

        Assert.Contains("public internet", error.Message);
    }

    [Fact]
    public void The_push_client_follows_no_redirects()
    {
        using var handler = PushEndpoints.CreateHandler();

        Assert.False(handler.AllowAutoRedirect);
        Assert.NotNull(handler.ConnectCallback);
    }

    [Fact]
    public async Task A_failed_send_logs_neither_the_endpoint_nor_the_exception()
    {
        const string endpoint = "https://push.example.test/send/very-secret-capability";
        var logger = new KeptLogger<WebPushSender>();
        using var sender = new WebPushSender(Configured(), new Clients(new Throwing(endpoint)), logger);

        var result = await sender.SendAsync(new PushTarget(endpoint, P256dh, Auth), "{}", TimeSpan.FromHours(1), CancellationToken.None);

        Assert.Equal(PushResult.Failed, result);
        var entry = Assert.Single(logger.Entries);
        Assert.Null(entry.Exception);
        Assert.DoesNotContain("very-secret-capability", entry.Message);
        Assert.Contains(nameof(HttpRequestException), entry.Message);
    }

    [Fact]
    public async Task An_endpoint_saved_before_the_check_is_skipped_when_sending()
    {
        var logger = new KeptLogger<WebPushSender>();
        var clients = new Clients(new Throwing("unused"));
        using var sender = new WebPushSender(Configured(), clients, logger);

        var result = await sender.SendAsync(new PushTarget("https://10.0.0.1/send/abc", P256dh, Auth), "{}", TimeSpan.FromHours(1), CancellationToken.None);

        Assert.Equal(PushResult.Failed, result);
        Assert.Equal(0, clients.Created);
    }

    [Fact]
    public async Task Many_sends_at_once_share_one_vapid_key()
    {
        var clients = new Clients(new Answering(HttpStatusCode.Created));
        using var sender = new WebPushSender(Configured(), clients, new KeptLogger<WebPushSender>());

        var results = await Task.WhenAll(Enumerable.Range(0, 20).Select(i =>
            sender.SendAsync(new PushTarget($"https://push.example.test/send/{i}", P256dh, Auth), "{}", TimeSpan.FromHours(1), CancellationToken.None)));

        Assert.All(results, r => Assert.Equal(PushResult.Sent, r));
    }

    // A real subscription's keys: a P-256 public point and 16 test bytes, as base64url
    private static readonly string P256dh = MakeP256dh();
    private static readonly string Auth = System.Buffers.Text.Base64Url.EncodeToString(new byte[16]);

    private static string MakeP256dh()
    {
        using var key = System.Security.Cryptography.ECDiffieHellman.Create(System.Security.Cryptography.ECCurve.NamedCurves.nistP256);
        var p = key.ExportParameters(false);
        return System.Buffers.Text.Base64Url.EncodeToString([0x04, .. p.Q.X!, .. p.Q.Y!]);
    }

    private static IOptions<NotificationOptions> Configured() => Options.Create(new NotificationOptions
    {
        VapidPublicKey = ApiFactory.Vapid.Public,
        VapidPrivateKey = ApiFactory.Vapid.Private,
    });

    private sealed class Clients(HttpMessageHandler handler) : IHttpClientFactory
    {
        public int Created { get; private set; }

        public HttpClient CreateClient(string name)
        {
            Created++;
            return new HttpClient(handler, disposeHandler: false);
        }
    }

    // Fails the way a client does, with the address in the message
    private sealed class Throwing(string endpoint) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            throw new HttpRequestException($"Connection refused ({endpoint})");
    }

    private sealed class Answering(HttpStatusCode status) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken) =>
            Task.FromResult(new HttpResponseMessage(status));
    }

    public sealed record LogEntry(LogLevel Level, string Message, Exception? Exception);

    public sealed class KeptLogger<T> : ILogger<T>
    {
        private readonly List<LogEntry> entries = [];

        public List<LogEntry> Entries
        {
            get { lock (entries) return [.. entries]; }
        }

        public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;

        public bool IsEnabled(LogLevel logLevel) => true;

        public void Log<TState>(LogLevel logLevel, EventId eventId, TState state, Exception? exception, Func<TState, Exception?, string> formatter)
        {
            lock (entries)
                entries.Add(new LogEntry(logLevel, formatter(state, exception), exception));
        }
    }
}

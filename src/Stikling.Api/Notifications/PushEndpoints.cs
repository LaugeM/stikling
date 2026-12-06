using System.Net;
using System.Net.Sockets;

namespace Stikling.Api.Notifications;

/// <summary>
/// Keeps Web Push from being a way into places the server can reach and the internet can't. A push
/// endpoint is an address a browser hands the app, so anyone can register one. It has to be an https
/// address with a host name, and when a message is sent the name is looked up and only addresses on the
/// public internet are connected to, so an endpoint that points at the server itself, the private network
/// or the cloud's metadata service never gets a request. Redirects aren't followed.
/// </summary>
public static class PushEndpoints
{
    /// <summary>The HTTP client the push messages go out on.</summary>
    public const string ClientName = "web-push";

    /// <summary>How long one push service gets to answer before the message counts as failed.</summary>
    public static readonly TimeSpan Timeout = TimeSpan.FromSeconds(15);

    /// <summary>
    /// Sets up the client for <see cref="WebPushSender"/>. It has no request logging, since a push
    /// endpoint is a secret address that lets anyone send to that device.
    /// </summary>
    public static IServiceCollection AddWebPush(this IServiceCollection services)
    {
        services.AddHttpClient(ClientName, client => client.Timeout = Timeout)
            .ConfigurePrimaryHttpMessageHandler(CreateHandler)
            .RemoveAllLoggers();
        services.AddSingleton<IPushSender, WebPushSender>();
        return services;
    }

    /// <summary>A handler that only connects to public addresses and never follows a redirect.</summary>
    public static SocketsHttpHandler CreateHandler() => new()
    {
        AllowAutoRedirect = false,
        UseProxy = false,
        UseCookies = false,
        ConnectTimeout = TimeSpan.FromSeconds(10),
        PooledConnectionLifetime = TimeSpan.FromMinutes(5),
        ConnectCallback = ConnectAsync,
    };

    /// <summary>
    /// Whether an endpoint can be kept: an https address on port 443 with a host name, not an address
    /// in numbers, not a name that only means something on a local network, and nothing before the host.
    /// The address it leads to is checked again on every send, since a name can change what it points at.
    /// </summary>
    public static bool IsAllowed(string endpoint)
    {
        if (!Uri.TryCreate(endpoint, UriKind.Absolute, out var address)
            || address.Scheme != Uri.UriSchemeHttps
            || address.HostNameType != UriHostNameType.Dns
            || address.Port != 443
            || address.UserInfo.Length > 0)
            return false;

        var host = address.IdnHost.TrimEnd('.').ToLowerInvariant();
        return host.Contains('.')
            && !LocalSuffixes.Any(suffix => host == suffix[1..] || host.EndsWith(suffix, StringComparison.Ordinal));
    }

    // Names that never lead to the public internet
    private static readonly string[] LocalSuffixes = [".localhost", ".local", ".internal", ".lan", ".home.arpa", ".intranet", ".corp"];

    /// <summary>Whether a request to this address would go out to the public internet.</summary>
    public static bool IsPublic(IPAddress address)
    {
        if (address.IsIPv4MappedToIPv6)
            address = address.MapToIPv4();

        if (address.AddressFamily == AddressFamily.InterNetwork)
            return IsPublicV4(address.GetAddressBytes());

        if (address.AddressFamily != AddressFamily.InterNetworkV6)
            return false;

        var b = address.GetAddressBytes();
        if (address.Equals(IPAddress.IPv6Any) || address.Equals(IPAddress.IPv6Loopback)
            || address.IsIPv6LinkLocal || address.IsIPv6SiteLocal || address.IsIPv6Multicast
            || (b[0] & 0xFE) == 0xFC)                                   // fc00::/7, unique local
            return false;

        // ::/96, the old IPv4-compatible form, and 2002::/16 (6to4) or 64:ff9b::/96 (NAT64), which carry an IPv4 address
        if (b.Take(12).All(x => x == 0))
            return false;
        if (b[0] == 0x20 && b[1] == 0x02)
            return IsPublicV4(b[2..6]);
        if (b[0] == 0x00 && b[1] == 0x64 && b[2] == 0xFF && b[3] == 0x9B && b.Skip(4).Take(8).All(x => x == 0))
            return IsPublicV4(b[12..16]);

        // 2001:db8::/32 is for documentation, and 2001::/32 is Teredo, which tunnels to anywhere
        if (b[0] == 0x20 && b[1] == 0x01 && ((b[2] == 0x0D && b[3] == 0xB8) || (b[2] == 0x00 && b[3] == 0x00)))
            return false;

        return true;
    }

    private static bool IsPublicV4(byte[] b) => !(
        b[0] == 0                                         // 0.0.0.0/8, "this network"
        || b[0] == 10                                     // 10.0.0.0/8, private
        || (b[0] == 100 && (b[1] & 0xC0) == 64)           // 100.64.0.0/10, carrier-grade NAT
        || b[0] == 127                                    // 127.0.0.0/8, loopback
        || (b[0] == 168 && b[1] == 63 && b[2] == 129 && b[3] == 16) // 168.63.129.16, Azure wireserver
        || (b[0] == 169 && b[1] == 254)                   // 169.254.0.0/16, link-local and the cloud metadata service
        || (b[0] == 172 && (b[1] & 0xF0) == 16)           // 172.16.0.0/12, private
        || (b[0] == 192 && b[1] == 0 && b[2] == 0)        // 192.0.0.0/24, protocol assignments
        || (b[0] == 192 && b[1] == 0 && b[2] == 2)        // 192.0.2.0/24, documentation
        || (b[0] == 192 && b[1] == 168)                   // 192.168.0.0/16, private
        || (b[0] == 198 && (b[1] & 0xFE) == 18)           // 198.18.0.0/15, benchmarking
        || (b[0] == 198 && b[1] == 51 && b[2] == 100)     // 198.51.100.0/24, documentation
        || (b[0] == 203 && b[1] == 0 && b[2] == 113)      // 203.0.113.0/24, documentation
        || b[0] >= 224);                                  // multicast, reserved and broadcast

    /// <summary>
    /// Looks the host up and connects to the first public address it has. A host with none is refused
    /// before anything is sent, which covers a name that resolves to the private network.
    /// </summary>
    public static async ValueTask<Stream> ConnectAsync(SocketsHttpConnectionContext context, CancellationToken cancellationToken)
    {
        var host = context.DnsEndPoint.Host;
        var addresses = IPAddress.TryParse(host, out var literal)
            ? [literal]
            : await Dns.GetHostAddressesAsync(host, cancellationToken);

        var allowed = addresses.Where(IsPublic).ToArray();
        if (allowed.Length == 0)
            throw new HttpRequestException("The push service's address isn't on the public internet.");

        var socket = new Socket(SocketType.Stream, ProtocolType.Tcp) { NoDelay = true };
        try
        {
            await socket.ConnectAsync(allowed, context.DnsEndPoint.Port, cancellationToken);
            return new NetworkStream(socket, ownsSocket: true);
        }
        catch
        {
            socket.Dispose();
            throw;
        }
    }
}

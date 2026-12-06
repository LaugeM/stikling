using System.Net;
using System.Security.Cryptography;
using Lib.Net.Http.WebPush;
using Lib.Net.Http.WebPush.Authentication;
using Microsoft.Extensions.Options;

namespace Stikling.Api.Notifications;

public record PushTarget(string Endpoint, string P256dh, string Auth);

public enum PushResult
{
    Sent,

    /// <summary>The push service says the subscription is gone (404 or 410). It is deleted.</summary>
    Gone,

    Failed,
}

/// <summary>Sends one Web Push message. Behind an interface so the tests can use a fake.</summary>
public interface IPushSender
{
    Task<PushResult> SendAsync(PushTarget target, string payloadJson, TimeSpan ttl, CancellationToken cancellationToken);
}

/// <summary>
/// Standard Web Push with VAPID, through Lib.Net.Http.WebPush. No paid push service is involved. The
/// messages go out on the <see cref="PushEndpoints.ClientName"/> client, which only reaches public
/// addresses and gives up after <see cref="PushEndpoints.Timeout"/>. An endpoint is a secret address,
/// so nothing logged here ever holds one: only a status code or the kind of error.
/// </summary>
public sealed class WebPushSender : IPushSender, IDisposable
{
    private readonly IOptions<NotificationOptions> options;
    private readonly IHttpClientFactory clients;
    private readonly ILogger<WebPushSender> logger;

    // Made once, by whichever send comes first, even when several start at the same moment
    private readonly Lazy<VapidAuthentication> vapid;

    public WebPushSender(IOptions<NotificationOptions> options, IHttpClientFactory clients, ILogger<WebPushSender> logger)
    {
        this.options = options;
        this.clients = clients;
        this.logger = logger;
        vapid = new Lazy<VapidAuthentication>(() =>
        {
            var settings = options.Value;
            return new VapidAuthentication(settings.VapidPublicKey!, settings.VapidPrivateKey!) { Subject = settings.Subject };
        }, LazyThreadSafetyMode.ExecutionAndPublication);
    }

    public async Task<PushResult> SendAsync(PushTarget target, string payloadJson, TimeSpan ttl, CancellationToken cancellationToken)
    {
        if (!options.Value.IsConfigured)
            return PushResult.Failed;

        // Checked again here, for subscriptions saved before the endpoint was checked when it was saved
        if (!PushEndpoints.IsAllowed(target.Endpoint))
        {
            logger.LogWarning("A push endpoint that isn't a public https address was skipped.");
            return PushResult.Failed;
        }

        try
        {
            var subscription = new PushSubscription { Endpoint = target.Endpoint };
            subscription.SetKey(PushEncryptionKeyName.P256DH, target.P256dh);
            subscription.SetKey(PushEncryptionKeyName.Auth, target.Auth);

            var message = new PushMessage(payloadJson) { TimeToLive = (int)ttl.TotalSeconds, Urgency = PushMessageUrgency.Normal };
            var client = new PushServiceClient(clients.CreateClient(PushEndpoints.ClientName)) { AutoRetryAfter = false };
            await client.RequestPushMessageDeliveryAsync(subscription, message, vapid.Value, cancellationToken);
            return PushResult.Sent;
        }
        catch (PushServiceClientException e) when (e.StatusCode is HttpStatusCode.NotFound or HttpStatusCode.Gone)
        {
            return PushResult.Gone;
        }
        catch (PushServiceClientException e)
        {
            logger.LogWarning("A push service answered {StatusCode}.", (int)e.StatusCode);
            return PushResult.Failed;
        }
        catch (Exception e) when (!cancellationToken.IsCancellationRequested
            && e is HttpRequestException or TaskCanceledException or FormatException or ArgumentException or CryptographicException or InvalidOperationException)
        {
            // The service couldn't be reached in time, its address isn't public, or the keys are not valid.
            // The exception's message and stack can quote the endpoint, so only its kind is logged
            logger.LogWarning("A push message could not be sent ({Error}).", e.GetType().Name);
            return PushResult.Failed;
        }
    }

    public void Dispose()
    {
        if (vapid.IsValueCreated)
            vapid.Value.Dispose();
    }
}

using System.Text.Json.Serialization;

namespace Stikling.Core.Notifications;

/// <summary>A device's Web Push subscription, as the app sends it to the API and the API reads it.</summary>
public record SubscriptionRequest(string? Endpoint, string? P256dh, string? Auth);

/// <summary>Names one device's subscription by its push address.</summary>
public record EndpointRequest(string? Endpoint);

/// <summary>
/// A person's schedule: the time zone, the time of day on a quarter hour as "HH:mm" (null turns it
/// off) and the text for each day that has something to say.
/// </summary>
public record DaysRequest(string? TimeZone, string? NotifyAt, List<NotificationDay>? Days);

/// <summary>
/// Asks the server to send a test to one device, with the title and text in the language of the app.
/// Without them the server sends its English text.
/// </summary>
public record TestRequest(string? Endpoint, string? Title = null, string? Body = null);

/// <summary>
/// The text of the notification for one day. The title is in the language of the app, since the
/// server doesn't know it. Without a title the server sends its English one.
/// </summary>
public record NotificationDay(
    [property: JsonPropertyName("day")] DateOnly Day,
    [property: JsonPropertyName("text")] string Text,
    [property: JsonPropertyName("title")] string? Title = null);

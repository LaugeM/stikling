using System.Security.Cryptography;
using Microsoft.AspNetCore.WebUtilities;

namespace Stikling.Api.Auth;

/// <summary>The random part of an address that is its own key: share links, public pages and invites.</summary>
internal static class LinkTokens
{
    /// <summary>16 random bytes as 22 characters of base64url.</summary>
    public static string New() => WebEncoders.Base64UrlEncode(RandomNumberGenerator.GetBytes(16));
}

using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.Net.Http.Headers;
using Stikling.Core.Sync;

namespace Stikling.Api.Sync;

/// <summary>
/// ETags for answers that are read again and again, so a caller who already has the answer gets a 304
/// without a body. A tag is a hash of what the answer is written from, and never of a time or a change
/// number, so it can't stay the same when the answer changes, and says nothing about changes that aren't in it.
/// </summary>
internal static class AnswerTag
{
    // A new version of the API or Core may write the same content differently
    private static readonly string Build =
        $"{typeof(AnswerTag).Assembly.ManifestModule.ModuleVersionId:N}{typeof(SyncRules).Assembly.ManifestModule.ModuleVersionId:N}";

    /// <summary>The tag for these parts. It is weak, since the same answer may be sent compressed or not.</summary>
    public static EntityTagHeaderValue Of(params string[] parts)
    {
        var hash = SHA256.HashData(JsonSerializer.SerializeToUtf8Bytes<string[]>([Build, .. parts]));
        return new EntityTagHeaderValue($"\"{Convert.ToHexStringLower(hash)}\"", isWeak: true);
    }

    /// <summary>Puts the tag on the answer, and says whether the caller already has it and should get a 304.</summary>
    public static bool IsHeldBy(HttpContext http, EntityTagHeaderValue tag)
    {
        http.Response.GetTypedHeaders().ETag = tag;
        return http.Request.GetTypedHeaders().IfNoneMatch
            .Any(held => held.Equals(EntityTagHeaderValue.Any) || held.Compare(tag, useStrongComparison: false));
    }
}

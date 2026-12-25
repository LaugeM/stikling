using System.IO.Compression;
using Microsoft.AspNetCore.ResponseCompression;

namespace Stikling.Api.Sync;

public static class AnswerCompression
{
    /// <summary>
    /// Compresses answers for callers that take it. The first sync of a large collection is many megabytes
    /// of JSON, which gets about ten times smaller.
    /// <para>
    /// Only the framework's own list of types is compressed, which is text like JSON and HTML. Photos and files
    /// are compressed already, and <c>text/event-stream</c> must never be added: /mcp answers with it, and a
    /// compressed stream holds events back.
    /// </para>
    /// <para>
    /// Compressing over HTTPS can give a secret away when another site can make the browser send the same signed-in
    /// request again and again (BREACH). Here a sign-in is a token the app adds itself and never a cookie, so another
    /// site can't.
    /// </para>
    /// </summary>
    public static IServiceCollection AddAnswerCompression(this IServiceCollection services)
    {
        services.AddResponseCompression(options =>
        {
            options.EnableForHttps = true;
            options.Providers.Add<BrotliCompressionProvider>();
            options.Providers.Add<GzipCompressionProvider>();
        });

        // The container has a quarter of a processor, so the fastest level
        services.Configure<BrotliCompressionProviderOptions>(brotli => brotli.Level = CompressionLevel.Fastest);
        services.Configure<GzipCompressionProviderOptions>(gzip => gzip.Level = CompressionLevel.Fastest);
        return services;
    }
}

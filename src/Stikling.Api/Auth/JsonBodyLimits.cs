using Microsoft.AspNetCore.Http.Features;
using Microsoft.AspNetCore.Http.Metadata;

namespace Stikling.Api.Auth;

/// <summary>
/// How large a JSON body each endpoint takes. Kestrel's own limit is 30 MB for every request, which is
/// far more than most endpoints ever need, and the body is read whole before the endpoint can look at
/// it. An endpoint names its limit with <see cref="WithJsonBodyLimit{TBuilder}"/>, and
/// <see cref="UseJsonBodyLimits"/> answers 413 for a body that says it is larger, and stops reading one
/// that turns out larger as it arrives. Photos and files read their bodies themselves with their own limits.
/// </summary>
public static class JsonBodyLimits
{
    /// <summary>A few names, ids or switches.</summary>
    public const long Small = 64 * 1024;

    /// <summary>Up to a month of text, like the days for notifications or the calendar.</summary>
    public const long Medium = 512 * 1024;

    /// <summary>One record, which can be <see cref="Stikling.Core.Sync.SyncRules.MaxRecordLength"/> characters, written as JSON.</summary>
    public const long Record = 1024 * 1024;

    /// <summary>
    /// A push of up to <see cref="Stikling.Core.Sync.SyncRules.BatchSize"/> records. The same as Kestrel's
    /// own limit, so a device that sends what it always could is never turned away.
    /// </summary>
    public const long Push = 30 * 1024 * 1024;

    private sealed class Limit(long bytes) : IRequestSizeLimitMetadata
    {
        public long? MaxRequestBodySize => bytes;
    }

    public static TBuilder WithJsonBodyLimit<TBuilder>(this TBuilder builder, long bytes) where TBuilder : IEndpointConventionBuilder =>
        builder.WithMetadata(new Limit(bytes));

    /// <summary>Enforces the limits. Call it after routing, so the endpoint is known.</summary>
    public static IApplicationBuilder UseJsonBodyLimits(this IApplicationBuilder app) =>
        app.Use(async (context, next) =>
        {
            if (context.GetEndpoint()?.Metadata.GetMetadata<IRequestSizeLimitMetadata>()?.MaxRequestBodySize is { } max)
            {
                if (context.Request.ContentLength > max)
                {
                    context.Response.StatusCode = StatusCodes.Status413PayloadTooLarge;
                    await Results.Problem($"The body can be at most {max / 1024} KB.", statusCode: StatusCodes.Status413PayloadTooLarge)
                        .ExecuteAsync(context);
                    return;
                }

                // Kestrel stops a body sent without a length as soon as it passes the limit
                if (context.Features.Get<IHttpMaxRequestBodySizeFeature>() is { IsReadOnly: false } feature)
                    feature.MaxRequestBodySize = max;
                else
                    context.Request.Body = new LimitedStream(context.Request.Body, max);
            }

            await next(context);
        });

    /// <summary>A body that throws once more than the limit has been read, where the server can't be told the limit.</summary>
    private sealed class LimitedStream(Stream inner, long max) : Stream
    {
        private long read;

        public override bool CanRead => true;
        public override bool CanSeek => false;
        public override bool CanWrite => false;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => read; set => throw new NotSupportedException(); }

        public override int Read(byte[] buffer, int offset, int count) => Count(inner.Read(buffer, offset, count));

        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default) =>
            Count(await inner.ReadAsync(buffer, cancellationToken));

        public override async Task<int> ReadAsync(byte[] buffer, int offset, int count, CancellationToken cancellationToken) =>
            Count(await inner.ReadAsync(buffer.AsMemory(offset, count), cancellationToken));

        private int Count(int n)
        {
            read += n;
            if (read > max)
                throw new BadHttpRequestException("The request body is too large.", StatusCodes.Status413PayloadTooLarge);
            return n;
        }

        public override void Flush() { }
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();
        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
    }
}

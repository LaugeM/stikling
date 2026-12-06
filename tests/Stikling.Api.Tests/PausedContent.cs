using System.Net;
using System.Net.Http.Headers;

namespace Stikling.Api.Tests;

/// <summary>
/// A request body that sends its first byte and then waits until <see cref="Release"/>, so a test can
/// change something on the server while the request is already past its sign-in and policy checks.
/// </summary>
public sealed class PausedContent : HttpContent
{
    private readonly byte[] bytes;
    private readonly TaskCompletionSource release = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly TaskCompletionSource started = new(TaskCreationOptions.RunContinuationsAsynchronously);

    public PausedContent(byte[] bytes, string contentType)
    {
        this.bytes = bytes;
        Headers.ContentType = new MediaTypeHeaderValue(contentType);
    }

    /// <summary>
    /// Done once the first byte is on its way and the server has had a moment to start on the request.
    /// The server can't say when it is reading, so this waits a little longer to be sure.
    /// </summary>
    public async Task StartedAsync()
    {
        await started.Task.WaitAsync(TimeSpan.FromSeconds(30));
        await Task.Delay(TimeSpan.FromMilliseconds(500));
    }

    public void Release() => release.TrySetResult();

    protected override async Task SerializeToStreamAsync(Stream stream, TransportContext? context)
    {
        await stream.WriteAsync(bytes.AsMemory(0, 1));
        await stream.FlushAsync();
        started.TrySetResult();
        await release.Task;
        await stream.WriteAsync(bytes.AsMemory(1));
    }

    protected override bool TryComputeLength(out long length)
    {
        length = bytes.Length;
        return true;
    }
}

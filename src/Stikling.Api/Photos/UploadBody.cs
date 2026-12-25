namespace Stikling.Api.Photos;

/// <summary>Reads the bytes of a photo image or an attached file from a request.</summary>
internal static class UploadBody
{
    /// <summary>The body, or null when it is larger than <paramref name="maxBytes"/>.</summary>
    internal static async Task<byte[]?> ReadAsync(HttpRequest request, int maxBytes, CancellationToken cancellationToken)
    {
        if (request.ContentLength > maxBytes)
            return null;

        // Made as large as the request says the body is, so a file of several megabytes isn't copied each time
        // the buffer would have grown. The length was checked above, so nobody can ask for more than the limit
        using var body = new MemoryStream((int)(request.ContentLength ?? 0));
        var chunk = new byte[81920];
        int read;
        while ((read = await request.Body.ReadAsync(chunk, cancellationToken)) > 0)
        {
            if (body.Length + read > maxBytes)
                return null;
            body.Write(chunk, 0, read);
        }

        // A buffer that is exactly full is the body already, so it isn't copied once more
        return body.Length == body.Capacity ? body.GetBuffer() : body.ToArray();
    }
}

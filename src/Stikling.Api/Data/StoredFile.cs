namespace Stikling.Api.Data;

/// <summary>
/// The bytes of one attached file, kept in Blob Storage next to the photo images. The bytes are in
/// the blob, and this row says they are there and how big they are, so a collection's space can be
/// added up without asking Blob Storage.
/// </summary>
public class StoredFile
{
    public Guid CollectionId { get; set; }
    public Guid FileId { get; set; }
    public long Bytes { get; set; }

    /// <summary>"application/pdf", "image/webp" or "image/jpeg", from the bytes when they were sent.</summary>
    public string ContentType { get; set; } = "";

    public DateTimeOffset StoredAt { get; set; }

    /// <summary>
    /// The blob the bytes are in. Each upload goes to a new blob, so one that is turned away can't
    /// overwrite the bytes already here. Null for files sent before this was kept, which are in the
    /// blob named by <see cref="Files.FileStorage.LegacyBlobName"/>.
    /// </summary>
    public string? BlobName { get; set; }
}

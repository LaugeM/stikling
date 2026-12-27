using Microsoft.AspNetCore.Components;
using Microsoft.JSInterop;
using Stikling.Core.Models;
using Stikling.Core.Sync;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class PhotoServiceBatchTests
{
    private static readonly DateTimeOffset Now = new(2026, 6, 1, 12, 0, 0, TimeSpan.Zero);

    [Fact]
    public async Task RecordAsync_writes_all_photos_in_one_putMany_call()
    {
        var (service, js) = CreateService();
        var subjectId = Guid.NewGuid();
        var files = Enumerable.Range(0, 12).Select(i => new PhotoService.SavedFile(
            Guid.NewGuid().ToString("D"), 1600, 1200, "2026:06:01 10:00:00", $"p-{i}.jpg", Now)).ToList();

        var result = await service.RecordAsync(new PhotoService.SaveResponse(files, Failed: 1), SubjectType.Plant, subjectId);

        Assert.Equal(12, result.Saved.Count);
        Assert.Equal(1, result.Failed);
        Assert.Equal(0, result.Undated);
        Assert.Equal(0, js.PutCalls);
        Assert.Equal(1, js.PutManyCalls);
        Assert.Equal(12, js.LastPutManyCount);
        Assert.All(result.Saved, photo =>
        {
            Assert.Equal(Now, photo.CreatedAt);
            Assert.Equal(Now, photo.UpdatedAt);
            Assert.Equal(subjectId, photo.SubjectId);
        });
    }

    [Fact]
    public async Task RecordSavedAsync_writes_all_photos_in_one_putMany_and_queues_uploads_once()
    {
        var (service, js) = CreateService();
        var subjectId = Guid.NewGuid();
        var files = Enumerable.Range(0, 8).Select(i => new PhotoService.SavedFile(
            Guid.NewGuid().ToString("D"), 1600, 1200, "2026:06:01 10:00:00", $"p-{i}.jpg", Now)).ToList();

        var deferred = await service.RecordAsync(new PhotoService.SaveResponse(files, 0), SubjectType.Plant, subjectId, record: false);
        Assert.Equal(0, js.PutCalls);
        Assert.Equal(0, js.PutManyCalls);

        await service.RecordSavedAsync(deferred.Saved);

        Assert.Equal(0, js.PutCalls);
        Assert.Equal(1, js.PutManyCalls);
        Assert.Equal(8, js.LastPutManyCount);
        Assert.Equal(1, js.QueueUploadsCalls);
        Assert.Equal(8, js.LastQueueUploadsCount);
    }

    private static (PhotoService Service, RecordingJsRuntime Js) CreateService()
    {
        var js = new RecordingJsRuntime();
        var time = new FixedClock(Now);
        var db = new IndexedDb(js);
        var nav = new TestNav();
        var files = new DeviceFiles(js);
        var account = new AccountService(js, nav, files, new AccountSettings(null, null, null));
        var syncStore = new IndexedDbSyncStore(js);
        var collections = new CollectionsService(files, account, new EmptyProvider(), syncStore, nav, js);
        var repo = new IndexedDbPhotoRepository(db, time, collections);
        return (new PhotoService(js, repo, time), js);
    }

    private sealed class FixedClock(DateTimeOffset now) : TimeProvider
    {
        public override DateTimeOffset GetUtcNow() => now;
    }

    private sealed class EmptyProvider : IServiceProvider
    {
        public object? GetService(Type serviceType) => null;
    }

    private sealed class TestNav : NavigationManager
    {
        public TestNav() => Initialize("https://stikling.app/", "https://stikling.app/");
        protected override void NavigateToCore(string uri, bool forceLoad) { }
    }

    private sealed class RecordingJsRuntime : IJSRuntime
    {
        public int PutCalls { get; private set; }
        public int PutManyCalls { get; private set; }
        public int LastPutManyCount { get; private set; }
        public int QueueUploadsCalls { get; private set; }
        public int LastQueueUploadsCount { get; private set; }

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args) =>
            InvokeAsync<TValue>(identifier, CancellationToken.None, args);

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args)
        {
            if (identifier == "import")
                return ValueTask.FromResult((TValue)(object)new RecordingModule(this));
            return ValueTask.FromResult(default(TValue)!);
        }

        internal void Record(string identifier, object?[]? args)
        {
            if (identifier == "put") PutCalls++;
            else if (identifier == "putMany")
            {
                PutManyCalls++;
                if (args is { Length: >= 2 } && args[1] is System.Collections.ICollection c)
                    LastPutManyCount = c.Count;
            }
            else if (identifier == "queueUploads")
            {
                QueueUploadsCalls++;
                if (args is { Length: >= 1 } && args[0] is System.Collections.ICollection c)
                    LastQueueUploadsCount = c.Count;
            }
        }
    }

    private sealed class RecordingModule(RecordingJsRuntime runtime) : IJSObjectReference
    {
        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args) =>
            InvokeAsync<TValue>(identifier, CancellationToken.None, args);

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args)
        {
            runtime.Record(identifier, args);
            return ValueTask.FromResult(default(TValue)!);
        }

        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }
}

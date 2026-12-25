using Bunit;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class PendingTagRenamesTests : BunitContext
{
    [Theory]
    [InlineData("null", 0)]
    [InlineData("[null]", 0)]
    [InlineData("""[null,{"from":"rare","to":"Rare"},{"from":null,"to":"Rare"}]""", 1)]
    [InlineData("5", 0)]
    public async Task A_null_in_what_the_device_kept_is_left_out(string kept, int renames)
    {
        var module = JSInterop.SetupModule("./js/files.js");
        module.Setup<string?>("get", _ => true).SetResult(kept);
        var files = new DeviceFiles(JSInterop.JSRuntime);
        var pending = new PendingTagRenames(files, new CollectionsService(files, null!, null!, null!, null!, JSInterop.JSRuntime));

        Assert.Equal(renames, (await pending.LoadAsync()).Count);
    }
}

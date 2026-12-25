using Stikling.Core.People;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class CollectionTextTests
{
    [Fact]
    public void Plants_in_no_collection_are_only_here_also_when_nothing_waits_to_be_sent()
    {
        Assert.Equal("Only on this device", CollectionText.Unsent(new DeviceCopy(null, Records: 3)));
        Assert.Equal("Only on this device", CollectionText.Unsent(new DeviceCopy(null, Records: 3, Pending: 1)));
    }

    [Fact]
    public void Nothing_is_said_about_a_copy_that_is_sent_or_empty()
    {
        Assert.Null(CollectionText.Unsent(new DeviceCopy(null)));
        Assert.Null(CollectionText.Unsent(new DeviceCopy(null, Pending: 1, OnlySettings: true)));
        Assert.Null(CollectionText.Unsent(new DeviceCopy(null, Guid.NewGuid(), Records: 3)));
    }
}

using Stikling.Core.People;

namespace Stikling.Core.Tests;

public class DeviceCopiesTests
{
    private const string Anna = "anna", Bo = "bo";
    private static readonly Guid AnnaId = Guid.NewGuid();
    private static readonly Guid Kitchen = Guid.NewGuid();
    private static readonly Guid Garden = Guid.NewGuid();

    private static DeviceCopy MainCopy(string? subject = Anna, Guid? collection = null, int records = 3, int pending = 0) =>
        new(null, collection, subject is null ? null : AnnaId, subject, IsOwner: true, Name: collection is null ? null : "Kitchen", Records: records, Pending: pending);

    private static DeviceCopy Separate(Guid id, string? subject = Anna, int records = 3, int pending = 0) =>
        new(id, id, subject is null ? null : AnnaId, subject, IsOwner: true, Name: "Garden", Records: records, Pending: pending);

    private static CollectionRegistry List(Guid? main, params RegisteredCollection[] collections) => new(AnnaId, "Anna", main, [.. collections]);

    private static RegisteredCollection Row(Guid id, bool gone = false) => new(id, "Row", CollectionRole.Editor, true, true, Gone: gone);

    [Fact]
    public void One_copy_that_is_open_goes_and_nothing_has_to_be_told_apart()
    {
        var plan = DeviceCopies.Removal([MainCopy(collection: Kitchen)], Anna, null);

        Assert.Single(plan.Goes);
        Assert.True(plan.IsJustTheOpenCopy(null));
    }

    [Fact]
    public void An_empty_main_database_beside_the_open_copy_is_not_worth_a_word()
    {
        var plan = DeviceCopies.Removal([MainCopy(null, records: 0), Separate(Garden)], Anna, Garden);

        Assert.True(plan.IsJustTheOpenCopy(Garden));
    }

    [Fact]
    public void Somebody_elses_copy_always_stays_even_when_it_is_the_open_one()
    {
        var plan = DeviceCopies.Removal([MainCopy(Bo, Kitchen), Separate(Garden)], Anna, null);

        Assert.Equal([Garden], plan.Goes.Select(c => c.Id));
        Assert.Equal([null], plan.Stays.Select(c => c.Id));
        Assert.False(plan.IsJustTheOpenCopy(null));
    }

    [Fact]
    public void A_copy_nobody_can_place_goes_only_while_it_is_open()
    {
        DeviceCopy[] copies = [MainCopy(null), Separate(Garden, null)];

        Assert.Equal([null], DeviceCopies.Removal(copies, Anna, null).Goes.Select(c => c.Id));
        Assert.Equal([Garden], DeviceCopies.Removal(copies, Anna, Garden).Goes.Select(c => c.Id));
        Assert.Equal([null], DeviceCopies.Removal(copies, Anna, Garden).Stays.Select(c => c.Id));
    }

    [Fact]
    public void Plants_that_are_in_no_collection_are_named_before_they_go()
    {
        Assert.False(DeviceCopies.Removal([MainCopy(null)], Anna, null).IsJustTheOpenCopy(null));
    }

    [Fact]
    public void Without_a_known_person_nothing_that_belongs_to_somebody_goes()
    {
        var plan = DeviceCopies.Removal([MainCopy(collection: Kitchen), Separate(Garden)], null, null);

        Assert.Empty(plan.Goes);
        Assert.Equal(2, plan.Stays.Count);
    }

    [Fact]
    public void Deleting_an_account_can_leave_the_main_database()
    {
        var plan = DeviceCopies.Removal([MainCopy(collection: Kitchen), Separate(Garden)], Anna, null).KeepingMain();

        Assert.Equal([Garden], plan.Goes.Select(c => c.Id));
        Assert.Equal([null], plan.Stays.Select(c => c.Id));
    }

    [Fact]
    public void Signed_out_every_separate_copy_with_something_in_it_is_listed()
    {
        DeviceCopy[] copies = [MainCopy(collection: Kitchen), Separate(Garden), Separate(Guid.NewGuid(), records: 0)];

        Assert.Equal([Garden], DeviceCopies.OutOfReach(copies, null, null, null).Select(c => c.Id));
    }

    [Fact]
    public void Signed_in_only_what_no_row_opens_is_listed()
    {
        var old = Guid.NewGuid();
        DeviceCopy[] copies = [MainCopy(collection: Kitchen), Separate(Garden), Separate(old)];

        Assert.Equal([old], DeviceCopies.OutOfReach(copies, List(Kitchen, Row(Kitchen), Row(Garden, gone: true)), Anna, null).Select(c => c.Id));
    }

    [Fact]
    public void The_main_database_is_listed_while_no_row_opens_it()
    {
        DeviceCopy[] lost = [MainCopy(collection: Kitchen), Separate(Garden)];
        var list = List(Garden, Row(Garden));

        Assert.Empty(DeviceCopies.OutOfReach(lost, list, Anna, null));
        Assert.Equal([null], DeviceCopies.OutOfReach(lost, list, Anna, Garden).Select(c => c.Id));

        // The row still opens it when the person is in the collection, or it is waiting for an answer
        Assert.Empty(DeviceCopies.OutOfReach(lost, List(Kitchen, Row(Kitchen), Row(Garden)), Anna, Garden));
        Assert.Empty(DeviceCopies.OutOfReach([MainCopy(null), Separate(Garden)], List(Kitchen, Row(Kitchen), Row(Garden)), Anna, Garden));

        // Somebody else's copy of a collection the person is in has no row of its own
        Assert.Equal([null], DeviceCopies.OutOfReach([MainCopy(Bo, Garden), Separate(Garden)], list, Anna, Garden).Select(c => c.Id));
    }

    [Fact]
    public void A_collection_with_the_servers_name_is_only_called_yours_to_the_person_whose_it_is()
    {
        var copy = Separate(Garden) with { Name = CollectionNames.ServerDefault, PersonName = "Anna" };

        Assert.Equal(CollectionLabelKind.Yours, copy.LabelFor(Anna)!.Value.Kind);
        Assert.Equal(new CollectionLabel(CollectionLabelKind.Owners, "Anna"), copy.LabelFor(Bo));
        Assert.Equal(new CollectionLabel(CollectionLabelKind.Owners, "Anna"), copy.LabelFor(null));
        Assert.Null(MainCopy(null).LabelFor(Anna));
    }

    [Fact]
    public void The_person_behind_a_sign_in_is_known_from_their_copies()
    {
        Assert.Equal(AnnaId, DeviceCopies.PersonFor([MainCopy(null), Separate(Garden)], Anna));
        Assert.Null(DeviceCopies.PersonFor([MainCopy(null), Separate(Garden)], Bo));
    }
}

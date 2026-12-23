using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Moving;
using Stikling.Core.People;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Moving_and_file_writes_include_a_household_move() => MovingAndFiles.Household();

    private static partial class MovingAndFiles
    {
        public static async Task Household()
        {
            var cases = new List<Case>();
            RoomPlan Choice(int n, RoomMove action, string? name = null) => new(Id(n),action,name);
            JsonElement P(int n,int? place, DateOnly? since=null, string state="Active", bool gone=false) => Json(new {
                id=Id(n), nickname="Plant "+n, status=state, placeId=place.HasValue ? Id(place.Value) : (Guid?)null,
                wateringSince=since, livesElsewhere=gone, createdAt=Old, updatedAt=Old, future=new { pin=7 } });
            JsonElement B(int n,int? place,string stage="Started") => Json(new {
                id=Id(n), nickname="Batch "+n, stage, startedOn=Today.AddDays(-20),initialCount=1,placeId=place.HasValue ? Id(place.Value) : (Guid?)null,
                createdAt=Old,updatedAt=Old, future="keep" });
            var positions = new[] { Room(1,left:false),Room(2,left:false),Room(3,1,left:false),Room(4,left:false),Room(5) };
            async Task Example(string title,RoomPlan[] choices, JsonElement[]? plants=null,JsonElement[]? batches=null,
                int daysAgo=0,CollectionRole role=CollectionRole.Editor)
            {
                var writes=new List<object>(); var next=901;
                Guid Allocate() => Id(next++);
                var r=new Rooms(writes,Allocate); var p=new Plants(writes); var b=new Batches(writes);
                foreach(var row in positions) r.Seed(row);
                foreach(var row in plants ?? []) p.Seed(row);
                foreach(var row in batches ?? []) b.Seed(row);
                var day=Today.AddDays(-daysAgo);
                var service = new MovingService(r,p,b,new History(writes,Allocate),Time);
                var refused=!HelperSync.MaySend("plants",Json(new { }),new MemberAccess(Id(50),role,false,false));
                MoveResult? result = null;
                if(!refused) try { result=await service.MoveAsync(new MovePlan(day,choices)); }
                catch(Exception e) when (e is ArgumentException or InvalidOperationException or JsonException) { refused=true; }
                cases.Add(new(title,new { now=Now,person=Id(50),role,day,choices,rooms=positions,plants=plants ?? [],batches=batches ?? [] },
                    new { refused,result,writes }));
            }
            await Example("The whole household moves into a brand new room.",[Choice(1,RoomMove.GoesTo,"  Porch  ")],
                [P(20,1),P(21,3),P(22,null),P(23,1,state:"Died"),P(24,1,gone:true)],[B(30,3),B(31,1,"Done")]);
            await Example("Two rooms share the new room despite casing and spaces.",[Choice(1,RoomMove.GoesTo,"Glass"),Choice(2,RoomMove.GoesTo," glass ")],
                [P(20,2)],[B(30,1)],daysAgo:3);
            await Example("An unchosen room is reused as destination.",[Choice(1,RoomMove.GoesTo,"place 2")],[P(20,1)]);
            await Example("A departing room with the same name is not reused.",[Choice(1,RoomMove.GoesTo,"Place 1")],[P(20,1)]);
            await Example("The last choice for a duplicate room is decisive.",[Choice(1,RoomMove.GoesTo,"Discard"),Choice(1,RoomMove.PlaceLater)],[P(20,3)], [B(30,1)]);
            await Example("A cabinet travels intact and future watering baselines are retained.",[Choice(1,RoomMove.CameAlong)],[P(20,3,Today)],daysAgo:4);
            await Example("A left room remains and can still be counted.",[Choice(1,RoomMove.LeftBehind)],[P(20,3)],[B(30,1)]);
            await Example("Preexisting unplaced subjects count even when the plan has no choices.",[],[P(20,5)],[B(30,5)]);
            await Example("An empty household has no histories.",[]);
            await Example("A day in the future is rejected.",[],daysAgo:-1);
            await Example("An absent room invalidates the plan before any write.",[Choice(1,RoomMove.PlaceLater),Choice(99,RoomMove.PlaceLater)]);
            await Example("Spots are not current rooms.",[Choice(3,RoomMove.CameAlong)]);
            await Example("A former room is not available as a choice.",[Choice(5,RoomMove.CameAlong)]);
            await Example("A slash in a proposed new room is invalid.",[Choice(1,RoomMove.GoesTo,"one/two")]);
            await Example("An absent proposed room name is invalid.",[Choice(1,RoomMove.GoesTo)]);
            await Example("A viewer cannot move the collection.",[],role:CollectionRole.Viewer);
            Check("moving-house.json","Actual MovingService household moves, with deterministic room and history ids in creation order.",cases);
        }
    }
}

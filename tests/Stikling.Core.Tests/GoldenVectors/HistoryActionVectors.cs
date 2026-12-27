using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Photos;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task History_actions_match_the_records_saved_by_the_services() => HistoryExamples.Run();

    private static class HistoryExamples
    {
        private static readonly Guid Subject = Id(80), EntryId = Id(81), PhotoId = Id(82), MarkId = Id(83), Fresh = Id(99);
        private static readonly DateTimeOffset Earlier = RoundNow.AddDays(-3);
        private sealed record Write(string Kind, JsonObject Record);
        private sealed class World(CollectionRole role)
        {
            public List<Write> Writes = [];
            public JsonElement Capture<T>(string kind, JsonElement? old, T row, bool firstSave = false, bool deleting = false) where T : Entity
            {
                if (old is null) row.Id = Fresh;
                if (firstSave && row.CreatedAt == default) row.CreatedAt = RoundNow;
                row.TouchUpdatedAt(RoundNow);
                if (deleting) row.DeletedAt = row.UpdatedAt;
                var after = JsonNode.Parse(Json(row).GetRawText())!.AsObject();
                if (old is { } raw)
                {
                    var before = JsonNode.Parse(Json(Read<T>(raw)).GetRawText())!.AsObject();
                    var merged = JsonNode.Parse(raw.GetRawText())!.AsObject();
                    foreach (var (key, value) in after)
                    {
                        if (JsonNode.DeepEquals(value, before[key])) continue;
                        var names = merged.Select(p => p.Key).Where(k => k.Equals(key,StringComparison.OrdinalIgnoreCase)).ToArray();
                        foreach (var shadow in names.SkipLast(1)) merged.Remove(shadow);
                        merged[names.LastOrDefault() ?? key] = value?.DeepClone();
                    }
                    after = merged;
                }
                var access = new MemberAccess(RoundPerson, role, false, false);
                if ((old is { } existing && !HelperSync.MaySend(kind, existing, access)) || !HelperSync.MaySend(kind, Json(after), access))
                    throw new InvalidOperationException("The role cannot send this record.");
                // Written twice in one action, only the last one is what another device reads
                var write = new Write(kind,after);
                var earlier = Writes.FindIndex(o => o.Kind == kind && Read<T>(Json(o.Record)).Id == row.Id);
                if (earlier < 0) Writes.Add(write); else Writes[earlier] = write;
                return Json(after);
            }
        }
        private sealed class History(World w, JsonElement[] rows) : ITimelineRepository
        {
            private int At(Guid id) => Array.FindIndex(rows, r => r.GetProperty("id").GetGuid() == id);
            private void Save(TimelineEntry row, bool deleting = false) { var i = At(row.Id); rows[i] = w.Capture("timeline",rows[i],row,deleting:deleting); }
            public Task<TimelineEntry?> GetWithDeletedAsync(Guid id) => Task.FromResult(At(id) is var i and >= 0 ? Read<TimelineEntry>(rows[i]) : null);
            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid id) => Task.FromResult(TimelineOrder.NewestFirst(rows.Select(Read<TimelineEntry>).Where(e => e.SubjectId == id)));
            public Task AddAsync(TimelineEntry row) { row.CreatedBy ??= RoundPerson; if(row.OccurredAt==default) row.OccurredAt=RoundNow; w.Capture("timeline", null,row,true); return Task.CompletedTask; }
            public Task UpdateAsync(TimelineEntry row) { Save(row); return Task.CompletedTask; }
            public Task DeleteAsync(Guid id) { Save(Read<TimelineEntry>(rows[At(id)]),deleting:true); return Task.CompletedTask; }
            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(int count, IReadOnlySet<Guid> subjects, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
        }
        private sealed class Photos(World w, JsonElement[] rows) : IPhotoRepository
        {
            public Task<Photo?> GetAsync(Guid id) => Task.FromResult(rows.Select(Read<Photo>).SingleOrDefault(p => p.Id == id && !p.IsDeleted));
            public Task<Photo?> GetWithDeletedAsync(Guid id) => Task.FromResult(rows.Select(Read<Photo>).SingleOrDefault(p => p.Id == id));
            public Task UpdateAsync(Photo p) { w.Capture("photos",rows.Single(r => r.GetProperty("id").GetGuid()==p.Id),p); return Task.CompletedTask; }
            public Task<IReadOnlyList<Photo>> GetForAsync(Guid id) => throw new NotSupportedException();
            public Task<IReadOnlyList<Photo>> GetOfKindAsync(SubjectType type) => throw new NotSupportedException();
            public Task<IReadOnlyList<Photo>> GetAllAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, Photo>> GetNewestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlySet<Guid>> GetDeletedIdsAsync() => throw new NotSupportedException();
            public Task AddAsync(Photo p) => throw new NotSupportedException();
            public Task DeleteAsync(Guid id) => throw new NotSupportedException();
        }
        private sealed class Marks(World w, JsonElement[] rows) : IPhotoMarkupRepository
        {
            public Task<IReadOnlyList<PhotoMarkup>> GetAllAsync() => Task.FromResult<IReadOnlyList<PhotoMarkup>>([..rows.Select(Read<PhotoMarkup>).Where(m=>!m.IsDeleted)]);
            public Task<IReadOnlyList<PhotoMarkup>> GetForPhotoAsync(Guid id) => throw new NotSupportedException();
            private JsonElement? Old(Guid id) => rows.Where(r=>r.GetProperty("id").GetGuid()==id).Cast<JsonElement?>().SingleOrDefault();
            public Task SaveAsync(PhotoMarkup m) { if(m.Validate().Count>0) throw new InvalidOperationException("Invalid markup."); w.Capture("photoMarkups",Old(m.Id),m,true); return Task.CompletedTask; }
            public Task DeleteAsync(Guid id) { var old=Old(id)!.Value; w.Capture("photoMarkups",old,Read<PhotoMarkup>(old),deleting:true); return Task.CompletedTask; }
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            JsonObject Obj(object value) => JsonNode.Parse(Json(value).GetRawText())!.AsObject();
            JsonObject Entry() => Obj(new { id=EntryId, createdBy=RoundPerson, subjectType="Plant", subjectId=Subject, kind="Note", occurredAt=Earlier, photoIds=new[]{PhotoId}, text=(string?)null, createdAt=Earlier, updatedAt=Earlier, future=new { x=7 } });
            JsonObject Photo() => Obj(new { id=PhotoId, createdBy=RoundPerson, subjectId=Subject, subjectType="Plant", takenAt=Earlier.ToOffset(RoundOffset), createdAt=Earlier, updatedAt=Earlier, future=new { keep=true } });
            JsonObject Mark() => Obj(new { id=MarkId, photoId=PhotoId, shape="Circle", x1=.1,y1=.2,x2=.3,y2=.4,label="Old",createdAt=Earlier,updatedAt=Earlier,future=new { comments=true } });
            JsonObject E(string key, object? val) { var e=Entry(); e[key]=JsonSerializer.SerializeToNode(val); return e; }
            JsonObject P(string key, object? val) { var p=Photo(); p[key]=JsonSerializer.SerializeToNode(val); return p; }
            JsonObject M(string key, object? val) { var m=Mark(); m[key]=JsonSerializer.SerializeToNode(val); return m; }
            async Task Example(string name,string action, JsonObject[]? es=null, JsonObject[]? ps=null, JsonObject[]? ms=null,
                string? day=null,bool flag=false,string? label=null,double[]? pts=null,string shape="Arrow",
                CollectionRole role=CollectionRole.Editor,JsonObject[]? values=null,string language="en")
            {
                var entries=(es??[Entry()]).Select(x=>Json(x)).ToArray();
                var photos=(ps??[Photo()]).Select(x=>Json(x)).ToArray();
                var marks=(ms??[Mark()]).Select(x=>Json(x)).ToArray();
                var measurements=(values??[]).Select(x=>Json(x)).ToArray();
                pts??=[-.2,.12345,1.08,.77775];
                var w=new World(role);
                var h=new History(w,[..entries]);
                var p=new Photos(w,photos);
                var measure=new FakeMeasurementRepository();
                var history=new TimelineService(h,p,measure,new FixedTime(RoundNow,RoundOffset));
                var markup=new PhotoMarkupService(new Marks(w,marks));
                object? result=null;
                bool refused=false;
                var previousCulture=CultureInfo.CurrentCulture;
                try
                {
                    CultureInfo.CurrentCulture=CultureInfo.GetCultureInfo(language);
                    foreach(var raw in measurements) { var m=Read<Measurement>(raw); measure.Measurements[m.Id]=m; }
                    TimelineEntry Target() => Read<TimelineEntry>(entries[0]);
                    switch(action)
                    {
                        case "set": await history.SetComesBackAsync(Target(), day is null?null:DateOnly.Parse(day)); break;
                        case "done": await history.MarkCameBackDoneAsync(Target()); break;
                        case "again": await history.BringBackAgainAsync(Target()); break;
                        case "hide": await history.SetPhotoHiddenFromPublicPageAsync(Read<Photo>(photos[0]),flag); break;
                        case "ensure": result=await history.EnsureOnHistoryAsync(Read<Photo>(photos[0])); break;
                        case "clean": await history.RemoveEmptiedEntriesAsync(Subject,PhotoId,flag); break;
                        case "add": result=(await markup.AddAsync(PhotoId,Enum.Parse<MarkupShape>(shape),pts[0],pts[1],pts[2],pts[3]))?.Id; break;
                        case "move": result=(await markup.MoveAsync(MarkId,pts[0],pts[1],pts[2],pts[3]))?.Id; break;
                        case "label": result=(await markup.SetLabelAsync(MarkId,label))?.Id; break;
                        case "remove": await markup.RemoveAsync(MarkId); break;
                        default: throw new NotSupportedException();
                    }
                }
                catch(Exception ex) when (ex is InvalidOperationException or ArgumentException or JsonException)
                { refused=true; result=null; w.Writes.Clear(); }
                finally { CultureInfo.CurrentCulture=previousCulture; }
                cases.Add(new(name,new {action,language,entries,photos,marks,measurements,day,flag,label,pts,shape,role,now=RoundNow,personId=RoundPerson,zone="+01:00",subject=Subject,photoId=PhotoId,markId=MarkId,fresh=Fresh},new{refused,result,writes=w.Writes}));
            }
            var future=RoundDay.AddDays(6).ToString("yyyy-MM-dd");
            await Example("A note gets a future reminder without losing its other fields.","set",day:future);
            await Example("An unchanged past reminder is allowed.","set",[E("comesBackOn","2020-03-04")],day:"2020-03-04");
            await Example("Today cannot be picked as a new reminder.","set",day:RoundDay.ToString("yyyy-MM-dd"));
            await Example("A deleted entry cannot be scheduled.","set",[E("deletedAt",Earlier)],day:future);
            await Example("Changing the day clears a completed reminder.","set",[E("cameBackDoneOn","2020-01-02")],day:future);
            var duplicate=E("ComesBackOn","2020-03-03"); duplicate["comesBackOn"]="2020-03-04";
            await Example("The last spelling of the reminder wins.","set",[duplicate],day:future);
            await Example("Removing the day also clears the completion.","set",[E("comesBackOn","2020-03-03")]);
            var other=E("kind","Photo"); other["comesBackOn"]="2020-03-04";
            await Example("Only notes keep a reminder.","set",[other],day:future);
            await Example("Done uses the local day.","done");
            await Example("A helper may complete their own note.","done",role:CollectionRole.Helper);
            await Example("A helper cannot edit another person's note.","done",[E("createdBy",Id(91))],role:CollectionRole.Helper);
            await Example("A viewer cannot edit a reminder.","done",role:CollectionRole.Viewer);
            await Example("Without a reminder there is no next day.","again");
            await Example("An old leap day moves forward until after today.","again",[E("comesBackOn","2020-02-29")]);
            await Example("An existing future reminder advances a year.","again",[E("comesBackOn",future)]);
            await Example("An unreadable existing reminder is refused.","again",[E("comesBackOn","not-a-date")]);
            await Example("The hidden flag changes without moving a photo.","hide",flag:true);
            await Example("An unchanged hidden flag writes nothing.","hide",flag:false);
            await Example("The latest case variant of a hidden flag is edited.","hide",ps:[P("HiddenFromPublicPage",true)]);
            await Example("Helpers may unhide their own photos.","hide",ps:[P("hiddenFromPublicPage",true)],role:CollectionRole.Helper);
            await Example("Helpers may not hide another person's photos.","hide",ps:[P("createdBy",Id(91))],role:CollectionRole.Helper,flag:true);
            await Example("A linked photo already has a history line.","ensure");
            await Example("A new photo gets a history line with its original offset.","ensure",es:[]);
            await Example("A reference photo stays off the history.","ensure",es:[],ps:[P("isReference",true)]);
            await Example("A deleted photo stays off the history.","ensure",es:[],ps:[P("deletedAt",Earlier)]);
            await Example("A pot photo has no history entry.","ensure",es:[],ps:[P("subjectType","Pot")]);
            await Example("A propagation photo gets its own entry.","ensure",es:[],ps:[P("subjectType","Propagation")]);
            await Example("A helper cannot add a Photo entry here.","ensure",es:[],role:CollectionRole.Helper);
            await Example("A live picture keeps its entry.","clean");
            await Example("An entry is deleted after its last picture goes.","clean",ps:[]);
            await Example("Text keeps its entry even without photos.","clean",[E("text","Keep")],ps:[]);
            await Example("A soft-deleted picture no longer holds the entry.","clean",ps:[P("deletedAt",Earlier)]);
            var multi=E("id",Id(85)); multi["occurredAt"]=JsonSerializer.SerializeToNode(Earlier.AddMinutes(2));
            await Example("Multiple empty entries are removed in web order.","clean",[Entry(),multi],ps:[]);
            var mixed=Entry(); mixed.Remove("photoIds"); mixed["PhotoIds"]=JsonSerializer.SerializeToNode(new[]{PhotoId.ToString().ToUpperInvariant()});
            await Example("An uppercase link inside PhotoIds still removes the entry.","clean",[mixed],ps:[]);
            // Dated by a clock that was hours ahead, and deleted together when it is right again
            JsonObject Ahead(JsonObject row, int minutes) { row["updatedAt"]=JsonSerializer.SerializeToNode(RoundNow.AddMinutes(minutes)); return row; }
            JsonObject GonePhoto(int minutes) => Ahead(P("deletedAt",RoundNow.AddMinutes(minutes)),minutes);
            await Example("An entry is deleted at the time of its photo when that is later.","clean",[Ahead(Entry(),160)],ps:[GonePhoto(180)]);
            await Example("A photo gets the time of its entry when that is later.","clean",[Ahead(Entry(),180)],ps:[GonePhoto(160)]);
            await Example("Two entries and their photo are deleted at the latest of their times.","clean",[Ahead(Entry(),200),(JsonObject)multi.DeepClone()],ps:[GonePhoto(160)]);
            await Example("Less than a minute apart they keep their own times.","clean",[Ahead(Entry(),160)],ps:[GonePhoto(161)]);
            var height=Obj(new {id=Id(89),entryId=EntryId,kind="Height",value="2.50"});
            var leaves=Obj(new {id=Id(90),entryId=EntryId,kind="Leaves",value=1});
            await Example("Measurements keep a change entry and its English line.","clean",ps:[],values:[leaves,height]);
            await Example("A helper keeps their measured entry as a note.","clean",ps:[],flag:true,role:CollectionRole.Helper,values:[height]);
            await Example("An own kind keeps the entry.","clean",ps:[],values:[Obj(new{id=Id(92),entryId=EntryId,ownKindId=Id(93),ownKindName="Nodes",value=3})]);
            await Example("A future kind does not keep an entry by itself.","clean",ps:[],values:[Obj(new{id=Id(92),entryId=EntryId,kind="Future",value=3})]);
            await Example("A malformed measurement value cannot silently drop a photo entry.","clean",ps:[],values:[Obj(new{id=Id(92),entryId=EntryId,kind="Height",value="no"})]);
            await Example("An arrow clamps and rounds newly supplied coordinates.","add");
            await Example("A tiny arrow is not saved.","add",pts:[0,0,.0099,0]);
            await Example("An arrow exactly one percent long is saved.","add",pts:[0,0,.01,0]);
            await Example("Coincident circle points are refused without writes.","add",shape:"Circle",pts:[.5,.5,.5,.5]);
            await Example("A circle can be smaller than an arrow.","add",shape:"Circle",pts:[.1,.1,.1001,.1]);
            await Example("A helper cannot save a mark.","add",role:CollectionRole.Helper);
            await Example("Moving a mark keeps its label and extensions.","move");
            await Example("Unknown shapes are not moved.","move",ms:[M("shape","Future")]);
            await Example("A deleted mark is not moved.","move",ms:[M("deletedAt",Earlier)]);
            await Example("A tiny move writes nothing.","move",pts:[.3,.3,.3,.3]);
            await Example("Labels are trimmed and truncated.","label",label:"  "+new string('a',39)+" xyz  ");
            await Example("Blank labels are stored as null.","label",label:"  ");
            await Example("A missing mark is left alone.","label",ms:[],label:"x");
            await Example("A mark with an invalid coordinate cannot be relabelled.","label",ms:[M("x1",1.01)],label:"x");
            await Example("A quoted coordinate remains unchanged when labelling.","label",ms:[M("x1","+.5")],label:" keeps ");
            await Example("An unknown shape is never deleted.","remove",ms:[M("shape","Ellipse")]);
            await Example("Removing a known shape leaves a tombstone.","remove");
            await Example("Viewers may not delete a known mark.","remove",role:CollectionRole.Viewer);
            await Example("The smallest saved circle has four decimal places.","add",shape:"Circle",pts:[0,0,.0001,0]);
            await Example("A null hidden flag cannot quietly make a private photo public.","hide",ps:[P("hiddenFromPublicPage",null)],flag:false);
            await Example("A null reference flag cannot add a picture to history.","ensure",es:[],ps:[P("isReference",null)]);
            await Example("An unknown numeric subject stays off history.","ensure",es:[],ps:[P("subjectType",94)]);
            var futureKind=E("kind","94"); futureKind["comesBackOn"]="2020-03-04";
            await Example("A numeric future kind cannot keep a reminder.","set",[futureKind],day:future);
            JsonObject Own(int id,string name,int val) => Obj(new {id=Id(id),entryId=EntryId,ownKindId=Id(id+300),ownKindName=name,value=val});
            await Example("Danish names that compare equal retain their input order.","clean",ps:[],language:"da-DK",
                values:[Own(200,"Ål",3),Own(201,"Aal",2),Own(202,"Ål",1),Own(203,"Abel",4)]);
            await Example("An unreadable reminder cannot be marked done.","done",[E("comesBackOn","not-a-date")]);
            var shadowDate=E("comesBackOn","2020-03-04"); shadowDate["ComesBackOn"]="not-a-date";
            await Example("The effective spelling of a damaged reminder blocks completion.","done",[shadowDate]);
            async Task Rounded(string name, JsonNode n)
            {
                var value=Obj(new {id=Id(89),entryId=EntryId,kind="Height",value=0});
                value["value"]=n;
                await Example(name,"clean",ps:[],values:[value]);
            }
            await Rounded("A quoted overprecise height still keeps the entry.",JsonValue.Create("1.00000000000000000000000000001"));
            await Rounded("An unquoted overprecise height keeps the same decimal scale.",JsonNode.Parse("1.00000000000000000000000000001")!);
            await Rounded("At full precision the web reader keeps its nonzero tail.",JsonValue.Create("1.00000000000000000000000000005"));
            await Rounded("At fewer significant digits a midpoint can round to even.",JsonValue.Create("0.10000000000000000000000000005"));
            await Rounded("A carry at full precision is independent of the exponent spelling.",JsonValue.Create("100000000000000000000000000005e-29"));
            await Rounded("At ninety-six bits a midpoint below full precision can round down.",JsonValue.Create("8.0000000000000000000000000005"));
            await Rounded("An odd midpoint rounds to the even coefficient above.",JsonValue.Create("1.00000000000000000000000000015"));
            await Rounded("A fraction below the smallest decimal rounds to zero.",JsonValue.Create("5e-29"));
            await Rounded("A fraction above half the smallest decimal rounds up.",JsonValue.Create("6e-29"));
            await Rounded("A fraction at the maximum magnitude can still round down.",JsonValue.Create("79228162514264337593543950335.4"));
            await Rounded("An overflowing midpoint does not remove a measured entry.",JsonValue.Create("79228162514264337593543950335.5"));
            Check("history-actions.json","Timeline reminders, reference-photo history, empty photo entries and photo markup. Compare the returned value and ordered raw record writes.",cases);
        }
    }
}

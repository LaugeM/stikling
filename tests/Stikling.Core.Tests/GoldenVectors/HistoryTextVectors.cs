using System.Globalization;
using System.Xml.Linq;
using Stikling.Core.Models;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    // The web's own words, read from its resource files, so no translation is written here
    private static readonly Lazy<Dictionary<string, string>> EnglishLabels = new(() => LabelWords("Labels.resx"));
    private static readonly Lazy<Dictionary<string, string>> DanishLabels = new(() => LabelWords("Labels.da.resx"));

    private static Dictionary<string, string> LabelWords(string file)
    {
        var path = Path.Combine(GoldenVectorsDirectory(), "..", "..", "src", "Stikling.Web", "Resources", file);
        return XDocument.Load(path).Root!.Elements("data")
            .ToDictionary(e => e.Attribute("name")!.Value, e => e.Element("value")!.Value);
    }

    private static string WebLabel(Enum value, Dictionary<string, string> words)
    {
        var prefix = value switch
        {
            PlantStatus => "Status",
            LeftBecause => "LeftBecause",
            GrowingMedium => "Medium",
            LightLevel => "Light",
            PropagationStage => "Stage",
            PropagationType => "Type",
            RootingAid => "Aid",
            CareKind => "Care",
            Pest => "Pest",
            _ => null
        };
        return prefix is not null && words.TryGetValue(prefix + value, out var word) ? word : value.ToString();
    }

    private static readonly Func<Enum, string> EnglishHistoryLabel = value => WebLabel(value, EnglishLabels.Value);

    private static Case HistoryTextCase(string name, string text, TimelineKind kind = TimelineKind.Change,
        TimelineEvent? happened = null, params HistoryLine[] lines)
    {
        var entry = new TimelineEntry { Kind = kind, Event = happened, Text = text, Lines = lines.Length == 0 ? null : [.. lines] };
        var danish = CultureInfo.GetCultureInfo("da-DK");
        return new(name,
            new { text, kind = kind.ToString(), @event = happened?.ToString(), lines },
            new
            {
                parsed = HistoryText.Parse(text, EnglishHistoryLabel),
                en = HistoryText.Show(entry, EnglishHistoryLabel, EnglishHistoryLabel, CultureInfo.GetCultureInfo("en-GB")),
                da = HistoryText.Show(entry, v => WebLabel(v, DanishLabels.Value), EnglishHistoryLabel, danish),
            });
    }

    [Fact]
    public void History_text()
    {
        const string first = "Nook to the \"left\", 2";
        const string second = "Shelf, by the door to 3";
        var month = HistoryArg.Of(new DateOnly(2026, 3, 1));
        HistoryArg N(decimal n) => HistoryArg.Of(n);
        HistoryArg E(Enum e) => HistoryArg.Of(e);

        // What goes in each template. A null is a name a person typed.
        var values = new Dictionary<string, HistoryArg?[]>
        {
            ["StatusChanged"] = [E(PlantStatus.Died), E(PlantStatus.Active)],
            ["WhatHappened"] = [null],
            ["LeftBecause"] = [E(LeftBecause.LostTrack)],
            ["DepartureSoldToFor"] = [null, null],
            ["DepartureSoldTo"] = [null],
            ["DepartureSoldFor"] = [null],
            ["DepartureSwappedFor"] = [null],
            ["DepartureGivenToSwapped"] = [null, null],
            ["DepartureGivenTo"] = [null],
            ["RemovedFrom"] = [null],
            ["PlacedIn"] = [null],
            ["GotGrowLight"] = [null],
            ["GrowLightRemoved"] = [null],
            ["NowUnderGrowLight"] = [null],
            ["MovedTo"] = [null],
            ["MovedFromTo"] = [null, null],
            ["MediumChanged"] = [E(GrowingMedium.Sphagnum), E(GrowingMedium.CormRiser)],
            ["HowManyChanged"] = [N(1), N(12)],
            ["LightChangedFromUnset"] = [E(LightLevel.DirectSun)],
            ["LightChanged"] = [E(LightLevel.BrightIndirect), E(LightLevel.Low)],
            ["PottedInto"] = [null],
            ["NowStandsIn"] = [null],
            ["NowInMix"] = [null],
            ["FedEverySecond"] = [null],
            ["FedEveryThird"] = [null],
            ["FedEveryWatering"] = [null],
            ["Tagged"] = [null],
            ["Untagged"] = [null],
            ["MarkedNeedsAHand"] = [null],
            ["NoLongerNeedsAHand"] = [null],
            ["VerdictKept"] = [null],
            ["VerdictPassed"] = [null],
            ["VerdictUndecided"] = [null],
            ["VerdictRated"] = [N(4)],
            ["StartedMoveTo"] = [E(GrowingMedium.Leca)],
            ["SettledInSemiHydro"] = [N(1)],
            ["SettledIn"] = [E(GrowingMedium.Pon), N(3)],
            ["StoppedTrackingMove"] = [E(GrowingMedium.OrchidBark)],
            ["StageChanged"] = [E(PropagationStage.Rooted), E(PropagationStage.Rooting)],
            ["CountChanged"] = [N(2), N(3)],
            ["PottedUpChanged"] = [N(2), N(0)],
            ["GivenAwayChanged"] = [N(1), N(0)],
            ["FailedChanged"] = [N(1), N(2)],
            ["NewSetup"] = [null],
            ["FirstRootOnDay"] = [N(14)],
            ["FirstLeafOnDay"] = [N(30)],
            ["SeedsCameUp"] = [N(3), N(10)],
            ["CormSize"] = [N(12.5m)],
            ["RootingAids"] = [HistoryArg.OfAll([RootingAid.HumidityDome, RootingAid.HeatMat])],
            ["CutEndDriedDays"] = [N(1)],
            ["CutEndDriedHours"] = [N(5)],
            ["AddedToCollectionMonth"] = [month],
            ["AddedToCollectionYear"] = [N(2024)],
            ["AddedPropagatedMonth"] = [month],
            ["AddedPropagatedYear"] = [N(2025)],
            ["SplitOffFrom"] = [null],
            ["IdentifiedAs"] = [null],
            ["PottedTogetherWith"] = [null],
            ["PottedInWithIt"] = [null, N(3)],
            ["TakenOutOfPotOf"] = [null],
            ["PlantTakenOut"] = [null, N(2)],
            ["SomeDied"] = [N(1), N(4)],
            ["GaveSomeAway"] = [N(2), N(3)],
            ["GaveSomeTo"] = [N(2), null, N(3)],
            ["PottedUpOnTheirOwn"] = [N(2), null],
            ["Started"] = [N(1), E(PropagationType.Cutting), E(GrowingMedium.Water)],
            ["BatchOf"] = [N(6), E(PropagationType.AirLayer), E(GrowingMedium.Sphagnum)],
            ["PottedUp"] = [N(2), null],
            ["FailedWithReasonNote"] = [N(1), E(FailReason.DriedOut), null],
            ["FailedWithReason"] = [N(2), E(FailReason.NeverRooted)],
            ["FailedWithNote"] = [N(2), null],
            ["Failed"] = [N(3)],
            ["FinishedAll"] = [N(1), N(2), N(3)],
            ["FinishedPottedGiven"] = [N(1), N(2)],
            ["FinishedPottedFailed"] = [N(1), N(2)],
            ["FinishedGivenFailed"] = [N(1), N(2)],
            ["FinishedPotted"] = [N(5)],
            ["FinishedGiven"] = [N(5)],
            ["FinishedFailed"] = [N(5)],
            ["SoldToWho"] = [N(2), null, N(75)],
            ["SoldCuttings"] = [N(2), N(75)],
            ["GaveToWho"] = [N(2), null],
            ["GaveAway"] = [N(2)],
            ["SplitOff"] = [N(2)],
            ["ProblemOpened"] = [HistoryArg.OfAll([ProblemSign.YellowLeaves, ProblemSign.RootRot])],
            ["ProblemUpdateTrendActions"] = [E(ProblemTrend.Same), HistoryArg.OfAll([ProblemAction.MovedIt, ProblemAction.WateredLess])],
            ["ProblemUpdateTrend"] = [E(ProblemTrend.Worse)],
            ["ProblemUpdateActions"] = [HistoryArg.OfAll([ProblemAction.CutOffLeaves, ProblemAction.MoreLight])],
            ["ProblemClosed"] = [E(ProblemOutcome.WentAway)],
            ["PestFound"] = [E(Pest.FungusGnats)],
            ["PestTreatedWith"] = [E(Pest.SpiderMites), null],
            ["PestTreated"] = [E(Pest.Thrips)],
            ["PestChecked"] = [E(Pest.Mealybugs)],
            ["NewLeaf"] = [E(Variegation.AllWhite)],
            ["ReceivedFrom"] = [null],
            ["TextLine"] = [null],
        };

        var cases = new List<Case>();
        foreach (var key in HistoryText.Keys)
        {
            var given = values.GetValueOrDefault(key, []);
            string Write(string one, string two)
            {
                var texts = 0;
                var args = given.Select(a => a ?? HistoryArg.Of(texts++ == 0 ? one : two)).ToArray();
                return HistoryText.English(HistoryText.Line(key, args), EnglishHistoryLabel);
            }

            cases.Add(HistoryTextCase(key, Write(first, second)));
            if (given.Contains(null))
                cases.Add(HistoryTextCase(key + " with a line break in a name", Write("Top\nshelf", "Low\nshelf")));
        }

        string[] care =
        [
            "Watered",
            "Topped up (500 ml)",
            "Fertilised with Aroid feed (2 L): Silica, 0.5 ml/L · half strength",
            "Moisture reading: 4/10 · EC 1.2 · pH 5.80",
            "Repotted: moved to a bigger pot, with new bark",
            "Flushed (1.25 L): a note with (brackets)",
            "Pruned",
        ];
        foreach (var line in care)
            cases.Add(HistoryTextCase("care: " + line, line));

        cases.Add(HistoryTextCase("some lines can be read", "Went dormant\nSomething nobody wrote\nWoke up from dormancy"));
        cases.Add(HistoryTextCase("edited by hand", "Moved it next to the window yesterday"));
        cases.Add(HistoryTextCase("a value from a newer version", "Status: Frozen (was In collection)"));
        cases.Add(HistoryTextCase("a note is the person's own", "Went dormant", TimelineKind.Note));
        cases.Add(HistoryTextCase("a photo caption is the person's own", "Went dormant", TimelineKind.Photo));
        cases.Add(HistoryTextCase("a created entry is read", "Added to collection", TimelineKind.Created));
        cases.Add(HistoryTextCase("a propagated entry is read", "Potted up from a propagation", TimelineKind.Propagated));
        cases.Add(HistoryTextCase("only the first line under a problem", "Something's wrong: drooping\nWent dormant",
            happened: TimelineEvent.Problem));
        cases.Add(HistoryTextCase("only the first line under a new leaf", "New leaf: High\nWent dormant",
            happened: TimelineEvent.NewLeaf));
        cases.Add(HistoryTextCase("no text", ""));

        var dormant = HistoryText.Line("WentDormant");
        var newer = new HistoryLine { Key = "FromTheFuture" };
        cases.Add(HistoryTextCase("an unknown line keeps its saved words", "Went dormant\nSomething new",
            lines: [dormant, newer]));
        cases.Add(HistoryTextCase("an unknown line that can't be matched to its words", "Went dormant\nSomething\nnew",
            lines: [dormant, newer]));
        cases.Add(HistoryTextCase("an unknown value keeps its saved words", "Status: Frozen (was In collection)",
            lines: [HistoryText.Line("StatusChanged", new HistoryArg { Enum = "PlantStatus.Frozen" }, E(PlantStatus.Active))]));

        Check("history-text.json", "HistoryText.Parse and Show for old and new history entries in English and Danish.", cases);
    }
}

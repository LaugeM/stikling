using Stikling.Core.Guides;
using Stikling.Core.Models;

namespace Stikling.Core.Help;

/// <summary>The four parts of the Help page, in the order the page shows the topics of each.</summary>
public enum HelpBand
{
    /// <summary>Getting started, and where your data is kept.</summary>
    StartAndData,

    /// <summary>Today, care, plants, rooms, and the photos and history.</summary>
    Everyday,

    /// <summary>Propagations, pests, and the pots, mixes and products they use.</summary>
    PropagationAndPests,

    /// <summary>Names, buying plants, and sharing them.</summary>
    More
}

/// <summary>Which resource file the text of an entry is in.</summary>
public enum HelpSource
{
    /// <summary>Resources/Help.resx.</summary>
    Help,

    /// <summary>Resources/Calendar.resx, which has the two questions about the shared calendar.</summary>
    Calendar
}

/// <summary>Whether everyone sees an entry, or only where the app has accounts.</summary>
public enum HelpAvailability
{
    Always,
    AccountAvailable
}

/// <summary>
/// Whether a paragraph is shown to everyone, only where the app has accounts, or only where it has none.
/// The answers that differ are written as a paragraph each, so nothing is built from pieces at the end.
/// </summary>
public enum HelpWhen
{
    Always,
    AccountAvailable,
    NoAccount
}

/// <summary>A part of an answer. Every text is a key in the resource file of its entry.</summary>
public abstract record HelpBlock;

/// <summary>A paragraph.</summary>
/// <param name="Key">The key of the text.</param>
/// <param name="When">Who sees it.</param>
/// <param name="Markup">Whether the text has HTML in it, which is shown as it is rather than escaped.</param>
public sealed record HelpText(string Key, HelpWhen When = HelpWhen.Always, bool Markup = false) : HelpBlock;

/// <summary>
/// A paragraph with one value in it: the text that fits, which is the one for people with an account or the
/// other one. A value that does not apply is left empty rather than filled with words that do not fit.
/// </summary>
/// <param name="Key">The key of the paragraph, which has a value in it.</param>
/// <param name="VariantKey">The text that goes in where the app has accounts.</param>
/// <param name="OtherwiseKey">The text that goes in where it has none, or null to leave it empty.</param>
/// <param name="When">Who sees the paragraph.</param>
/// <param name="Markup">Whether the paragraph has HTML in it.</param>
public sealed record HelpFilled(string Key, string VariantKey, string? OtherwiseKey = null, HelpWhen When = HelpWhen.Always, bool Markup = false) : HelpBlock;

/// <summary>A paragraph with what a growing medium, or a kind of propagation, is filled in.</summary>
/// <param name="Key">The key of the paragraph, which has a value in it.</param>
/// <param name="Medium">The medium to explain, or null.</param>
/// <param name="Type">The kind of propagation to explain, or null.</param>
public sealed record HelpExplanation(string Key, GrowingMedium? Medium = null, PropagationType? Type = null) : HelpBlock;

/// <summary>The link to the list of guides, which stands where a paragraph would.</summary>
public sealed record HelpGuidesLink : HelpBlock;

/// <summary>A page an answer opens under it, so a question ends where the thing it is about can be done.</summary>
/// <param name="Href">The address of a page the More page lists, written as it stands there, like "backup".</param>
/// <param name="LabelKey">The key of the text of the link, in Resources/Help.resx.</param>
public sealed record HelpOpen(string Href, string LabelKey);

/// <summary>One question on the Help page, with its answers.</summary>
/// <param name="Id">The name in the address, help#Id. It stays the same when the answer moves to another topic.</param>
/// <param name="Key">The prefix of its keys: the question is Key + "Q" and the answers Key + "A1" and so on.</param>
/// <param name="Group">The heading it stands under, one of the ids in its topic's <see cref="HelpTopic.Groups"/>.</param>
/// <param name="Blocks">The answers, in the order they are shown.</param>
/// <param name="Source">The file its text is in.</param>
/// <param name="Needs">Whether everyone can read it, or only where the app has accounts.</param>
/// <param name="Essential">Whether it is one of the few answers worth reading first.</param>
/// <param name="Guides">The guides it points at, by <see cref="Stikling.Core.Guides.GuideBook"/> id, or null.</param>
/// <param name="Related">Other entries worth reading next, by entry id, or null.</param>
/// <param name="LegacyIds">Ids this entry used to be reached by, which keep working, or null.</param>
/// <param name="Opens">The pages it opens under its answers, or null.</param>
public sealed record HelpEntry(
    string Id,
    string Key,
    string Group,
    IReadOnlyList<HelpBlock> Blocks,
    HelpSource Source = HelpSource.Help,
    HelpAvailability Needs = HelpAvailability.Always,
    bool Essential = false,
    IReadOnlyList<string>? Guides = null,
    IReadOnlyList<string>? Related = null,
    IReadOnlyList<string>? LegacyIds = null,
    IReadOnlyList<HelpOpen>? Opens = null)
{
    /// <summary>The key of the question.</summary>
    public string QuestionKey => Key + "Q";

    /// <summary>Every key of text this entry uses, so a test can check each has an English and a Danish text.</summary>
    public IEnumerable<string> Keys
    {
        get
        {
            yield return QuestionKey;
            foreach (var key in Blocks.SelectMany(KeysOf))
                yield return key;
        }
    }

    private static IEnumerable<string> KeysOf(HelpBlock block)
    {
        switch (block)
        {
            case HelpText text:
                yield return text.Key;
                break;
            case HelpFilled filled:
                yield return filled.Key;
                yield return filled.VariantKey;
                if (filled.OtherwiseKey is not null)
                    yield return filled.OtherwiseKey;
                break;
            case HelpExplanation explanation:
                yield return explanation.Key;
                break;
        }
    }
}

/// <summary>A heading over a few entries of a topic.</summary>
/// <param name="Id">The name of the heading in the address of its part of the page.</param>
/// <param name="TitleKey">The key of the heading in Resources/Help.resx.</param>
public sealed record HelpGroup(string Id, string TitleKey);

/// <summary>
/// One part of the Help page: a title, a line about what it covers, the headings its entries stand under, and
/// the entries. The text is in Stikling.Web's Resources/Help.resx, see docs/dev/help-page.md.
/// </summary>
/// <param name="Id">The name in the address, help#Id. The nine the page had before the topics were regrouped keep theirs.</param>
/// <param name="TitleKey">The key of the title.</param>
/// <param name="LeadKey">The key of the line under the title.</param>
/// <param name="Band">The part of the page it is listed in.</param>
/// <param name="Groups">The headings, in the order they are shown.</param>
/// <param name="Entries">The questions, in the order they are shown, each under one of the headings.</param>
public sealed record HelpTopic(
    string Id,
    string TitleKey,
    string LeadKey,
    HelpBand Band,
    IReadOnlyList<HelpGroup> Groups,
    IReadOnlyList<HelpEntry> Entries);

/// <summary>What a fragment of an address points at: a topic, or one entry of a topic.</summary>
public sealed record HelpTarget(HelpTopic Topic, HelpEntry? Entry);

/// <summary>
/// Every question the Help page answers, in the order the page shows them, each under the headings of its topic.
/// The text is in Stikling.Web's Resources/Help.resx and Calendar.resx, and the page is
/// Stikling.Web/Pages/Help.razor, which the deploy also renders without a browser: docs/dev/help-page.md.
/// </summary>
public static class HelpBook
{
    public const string Start = "start";
    public const string Data = "data";
    public const string Today = "today";
    public const string Care = "care";
    public const string Plants = "plants";
    public const string Rooms = "rooms";
    public const string History = "history";
    public const string Propagations = "propagations";
    public const string Pests = "pests";
    public const string Supplies = "supplies";
    public const string Names = "names";
    public const string Buying = "buying";
    public const string Sharing = "sharing";

    /// <summary>The topics, in the order the page shows them.</summary>
    public static IReadOnlyList<HelpTopic> Topics { get; } =
    [
        new HelpTopic("start", "TopicGettingStarted", "LeadStart", HelpBand.StartAndData,
            [new HelpGroup("first-steps", "GroupFirstSteps"), new HelpGroup("finding-your-way", "GroupFindingYourWay"), new HelpGroup("devices", "GroupDevices")],
            [
                new HelpEntry("stikling-for", "StiklingFor", "first-steps", [new HelpText("StiklingForA1")], Essential: true),
                new HelpEntry("propagation", "Propagation", "first-steps", [new HelpText("PropagationA1"), new HelpText("PropagationA2", Markup: true)]),
                new HelpEntry("where-start", "WhereStart", "first-steps", [new HelpText("WhereStartA1", Markup: true), new HelpText("WhereStartA2")], Essential: true),
                new HelpEntry("try-before-adding-own-plants", "TryBeforeAddingOwnPlants", "first-steps", [new HelpText("TryBeforeAddingOwnPlantsA1", Markup: true)], Essential: true),
                new HelpEntry("see-tour-again", "SeeTourAgain", "first-steps", [new HelpText("SeeTourAgainA1", Markup: true)]),
                new HelpEntry("where-settings", "WhereSettings", "finding-your-way", [new HelpFilled("WhereSettingsA1", "WhereSettingsA1Variant", Markup: true)]),
                new HelpEntry("search-everything-at-once", "SearchEverythingAtOnce", "finding-your-way", [new HelpText("SearchEverythingAtOnceA1", Markup: true)]),
                new HelpEntry("other-language", "OtherLanguage", "finding-your-way", [new HelpText("OtherLanguageA1")]),
                new HelpEntry("use-inches", "UseInches", "finding-your-way", [new HelpText("UseInchesA1")]),
                new HelpEntry("bigger-text", "BiggerText", "finding-your-way", [new HelpText("BiggerTextA1", Markup: true), new HelpText("BiggerTextA2", Markup: true)], Related: ["screen-reader"]),
                new HelpEntry("screen-reader", "ScreenReader", "finding-your-way", [new HelpText("ScreenReaderA1"), new HelpText("ScreenReaderA2", Markup: true)], Related: ["bigger-text"]),
                new HelpEntry("keyboard-shortcuts", "KeyboardShortcuts", "finding-your-way", [new HelpText("KeyboardShortcutsA1")]),
                new HelpEntry("guides", "Guides", "finding-your-way", [new HelpText("GuidesA1"), new HelpGuidesLink()]),
                new HelpEntry("outside-pages", "OutsidePages", "finding-your-way", [new HelpText("OutsidePagesA1")]),
                new HelpEntry("report-problem", "ReportProblem", "finding-your-way", [new HelpText("ReportProblemA1", Markup: true)]),
                new HelpEntry("see-stikling-made", "SeeStiklingMade", "finding-your-way", [new HelpText("SeeStiklingMadeA1", Markup: true)]),
                new HelpEntry("put-on-phones-home", "PutOnPhoneSHome", "devices",
                    [
                        new HelpText("PutOnPhoneSHomeA1", Markup: true),
                        new HelpText("PutOnPhoneSHomeA2", Markup: true),
                        new HelpText("PutOnPhoneSHomeA3"),
                        new HelpText("PutOnPhoneSHomeA4")
                    ], Essential: true, Related: ["work-without-signal"]),
                new HelpEntry("use-on-computer", "UseOnComputer", "devices",
                    [
                        new HelpText("UseOnComputerA1"),
                        new HelpFilled("UseOnComputerA2", "UseOnComputerA2Variant", "UseOnComputerA2Variant2")
                    ]),
                new HelpEntry("work-without-signal", "WorkWithoutSignal", "devices",
                    [
                        new HelpFilled("WorkWithoutSignalA1", "WorkWithoutSignalA1Variant")
                    ], Essential: true, Related: ["put-on-phones-home"]),
                new HelpEntry("why-did-take-while-open", "WhyDidTakeWhileOpen", "devices", [new HelpText("WhyDidTakeWhileOpenA1", Markup: true)]),
            ]),
        new HelpTopic("data", "TopicDataBackups", "LeadData", HelpBand.StartAndData,
            [new HelpGroup("where-it-lives", "GroupWhereItLives"), new HelpGroup("backups", "GroupBackups"), new HelpGroup("your-account", "GroupYourAccount")],
            [
                new HelpEntry("unreadable", "Unreadable", "where-it-lives", [new HelpText("UnreadableA1")]),
                new HelpEntry("where-data-kept", "WhereDataKept", "where-it-lives",
                    [
                        new HelpText("WhereDataKeptA1", HelpWhen.AccountAvailable),
                        new HelpText("WhereDataKeptA2", HelpWhen.NoAccount)
                    ]),
                new HelpEntry("app-send-anything-when-something", "AppSendAnythingWhenSomething", "where-it-lives", [new HelpText("AppSendAnythingWhenSomethingA1", Markup: true)]),
                new HelpEntry("happens-if-clear-browser-or", "HappensIfClearBrowserOr", "where-it-lives",
                    [
                        new HelpText("HappensIfClearBrowserOrA1"),
                        new HelpText("HappensIfClearBrowserOrA2")
                    ]),
                new HelpEntry("back-up", "BackUp", "backups",
                    [
                        new HelpText("BackUpA1", Markup: true),
                        new HelpText("BackUpA2", HelpWhen.AccountAvailable),
                        new HelpText("BackUpA3"),
                        new HelpText("BackUpA4", Markup: true),
                        new HelpText("BackUpA5", Markup: true),
                        new HelpText("BackUpA6", Markup: true)
                    ], Essential: true, Related: ["move-new-phone"], Opens: [new HelpOpen("backup", "OpenBackup")]),
                new HelpEntry("get-photos-out-app", "GetPhotosOutApp", "backups", [new HelpText("GetPhotosOutAppA1", Markup: true)], Related: ["get-plants-into-spreadsheet"]),
                new HelpEntry("get-plants-into-spreadsheet", "GetPlantsIntoSpreadsheet", "backups",
                    [
                        new HelpText("GetPlantsIntoSpreadsheetA1", Markup: true)
                    ], Related: ["get-photos-out-app"]),
                new HelpEntry("move-new-phone", "MoveNewPhone", "backups",
                    [
                        new HelpText("MoveNewPhoneA1", HelpWhen.AccountAvailable),
                        new HelpText("MoveNewPhoneA2", HelpWhen.AccountAvailable, Markup: true),
                        new HelpText("MoveNewPhoneA3", HelpWhen.NoAccount, Markup: true),
                        new HelpText("MoveNewPhoneA4"),
                        new HelpText("MoveNewPhoneA5", Markup: true)
                    ], Related: ["back-up", "use-on-two-devices"]),
                new HelpEntry("use-on-two-devices", "UseOnTwoDevices", "backups",
                    [
                        new HelpText("UseOnTwoDevicesA1", HelpWhen.AccountAvailable),
                        new HelpText("UseOnTwoDevicesA2", HelpWhen.NoAccount)
                    ], Related: ["move-new-phone", "when-sync"]),
                new HelpEntry("need-account", "NeedAccount", "your-account",
                    [
                        new HelpText("NeedAccountA1", Markup: true),
                        new HelpText("NeedAccountA2", Markup: true)
                    ], Needs: HelpAvailability.AccountAvailable, Related: ["passkey", "when-sync"]),
                new HelpEntry("passkey", "Passkey", "your-account",
                    [
                        new HelpText("PasskeyA1", Markup: true),
                        new HelpText("PasskeyA2")
                    ], Needs: HelpAvailability.AccountAvailable, Related: ["need-account"]),
                new HelpEntry("when-sync", "WhenSync", "your-account",
                    [
                        new HelpText("WhenSyncA1", Markup: true),
                        new HelpText("WhenSyncA2"),
                        new HelpText("WhenSyncA3")
                    ], Needs: HelpAvailability.AccountAvailable, Related: ["need-account", "use-on-two-devices"]),
                new HelpEntry("limit-on-photos", "ThereLimitOnPhotos", "your-account", [new HelpText("ThereLimitOnPhotosA1")], Needs: HelpAvailability.AccountAvailable),
                new HelpEntry("happens-when-sign-out", "HappensWhenSignOut", "your-account",
                    [
                        new HelpText("HappensWhenSignOutA1"),
                        new HelpText("HappensWhenSignOutA2", Markup: true)
                    ], Needs: HelpAvailability.AccountAvailable, Related: ["delete-account"]),
                new HelpEntry("see-server-has-about-me", "SeeServerHasAboutMe", "your-account",
                    [
                        new HelpText("SeeServerHasAboutMeA1", Markup: true),
                        new HelpText("SeeServerHasAboutMeA2")
                    ], Needs: HelpAvailability.AccountAvailable),
                new HelpEntry("delete-account", "DeleteAccount", "your-account",
                    [
                        new HelpText("DeleteAccountA1", Markup: true),
                        new HelpText("DeleteAccountA2")
                    ], Needs: HelpAvailability.AccountAvailable, Related: ["happens-when-sign-out"]),
            ]),
        new HelpTopic("today", "TopicToday", "LeadToday", HelpBand.Everyday,
            [new HelpGroup("the-round", "GroupTheRound"), new HelpGroup("watering-on-the-day", "GroupWateringOnTheDay"), new HelpGroup("while-away", "GroupWhileAway"), new HelpGroup("flags-and-photos", "GroupFlagsAndPhotos"), new HelpGroup("notifications-and-calendar", "GroupNotificationsAndCalendar")],
            [
                new HelpEntry("shows-up-on-today", "ShowsUpOnToday", "the-round", [new HelpText("ShowsUpOnTodayA1"), new HelpText("ShowsUpOnTodayA2", Markup: true)]),
                new HelpEntry("look-at-these-first", "LookAtTheseFirst", "the-round",
                    [
                        new HelpText("LookAtTheseFirstA1", Markup: true),
                        new HelpText("LookAtTheseFirstA2", Markup: true)
                    ]),
                new HelpEntry("your-year", "YourYear", "the-round", [new HelpText("YourYearA1", Markup: true)], Opens: [new HelpOpen("year", "OpenYourYear")]),
                new HelpEntry("go-round-room", "GoRoundRoom", "the-round",
                    [
                        new HelpText("GoRoundRoomA1", Markup: true),
                        new HelpText("GoRoundRoomA2", Markup: true),
                        new HelpText("GoRoundRoomA3", Markup: true)
                    ]),
                new HelpEntry("walking-order", "WalkingOrder", "the-round", [new HelpText("WalkingOrderA1", Markup: true)]),
                new HelpEntry("daily-round", "DailyRound", "the-round", [new HelpText("DailyRoundA1", Markup: true)]),
                new HelpEntry("round-days", "RoundDays", "the-round", [new HelpText("RoundDaysA1", Markup: true), new HelpText("RoundDaysA2", Markup: true)]),
                new HelpEntry("what-is-easy-day", "WhatIsEasyDay", "the-round", [new HelpText("WhatIsEasyDayA1", Markup: true), new HelpText("WhatIsEasyDayA2", Markup: true)]),
                new HelpEntry("can-look-at-just-one-plant", "CanLookAtJustOnePlant", "the-round",
                    [
                        new HelpText("CanLookAtJustOnePlantA1", Markup: true),
                        new HelpText("CanLookAtJustOnePlantA2", Markup: true)
                    ]),
                new HelpEntry("water-lot-plants-at-once", "WaterLotPlantsAtOnce", "watering-on-the-day", [new HelpText("WaterLotPlantsAtOnceA1", Markup: true)], Opens: [new HelpOpen("water", "OpenWater")]),
                new HelpEntry("dont-have-moisture-meter", "DonTHaveMoistureMeter", "watering-on-the-day", [new HelpText("DonTHaveMoistureMeterA1", Markup: true)]),
                new HelpEntry("check-pot-by-weight", "CheckPotByWeight", "watering-on-the-day", [new HelpText("CheckPotByWeightA1", Markup: true)]),
                new HelpEntry("lost-track-watering", "LostTrackWatering", "watering-on-the-day",
                    [
                        new HelpText("LostTrackWateringA1", Markup: true),
                        new HelpText("LostTrackWateringA2", Markup: true)
                    ]),
                new HelpEntry("needs-a-hand", "NeedsAHand", "watering-on-the-day", [new HelpText("NeedsAHandA1", Markup: true), new HelpText("NeedsAHandA2", Markup: true)]),
                new HelpEntry("when-im-away", "HappensWhenMAway", "while-away",
                    [
                        new HelpText("HappensWhenMAwayA1", Markup: true),
                        new HelpText("HappensWhenMAwayA2", Markup: true)
                    ], Guides: [GuideBook.Wick], Related: ["week-ahead"], Opens: [new HelpOpen("away", "OpenAway")]),
                new HelpEntry("quiet-time", "QuietTime", "while-away", [new HelpText("QuietTimeA1", Markup: true)]),
                new HelpEntry("week-ahead", "WeekAhead", "while-away",
                    [
                        new HelpText("WeekAheadA1", Markup: true),
                        new HelpText("WeekAheadA2", Markup: true)
                    ], Related: ["when-im-away"]),
                new HelpEntry("make-sheet-for-plant-sitter", "MakeSheetForPlantSitter", "while-away",
                    [
                        new HelpText("MakeSheetForPlantSitterA1", Markup: true),
                        new HelpText("MakeSheetForPlantSitterA2", Markup: true),
                        new HelpText("MakeSheetForPlantSitterA3"),
                        new HelpText("MakeSheetForPlantSitterA4", Markup: true),
                        new HelpText("MakeSheetForPlantSitterA5", Markup: true)
                    ]),
                new HelpEntry("get-propagation-off-worth-look", "GetPropagationOffWorthLook", "flags-and-photos", [new HelpText("GetPropagationOffWorthLookA1")]),
                new HelpEntry("flag-something-later", "FlagSomethingLater", "flags-and-photos",
                    [
                        new HelpText("FlagSomethingLaterA1", Markup: true),
                        new HelpText("FlagSomethingLaterA2", Markup: true)
                    ], Related: ["why-today-ask-if-plant"]),
                new HelpEntry("photo-reminder", "PhotoReminder", "flags-and-photos", [new HelpText("PhotoReminderA1", Markup: true)]),
                new HelpEntry("why-is-there-an-old-photo", "WhyThereOldPhotoOn", "flags-and-photos", [new HelpText("WhyThereOldPhotoOnA1", Markup: true)]),
                new HelpEntry("what-anniversary-on-today", "WhatAnniversaryOnToday", "flags-and-photos", [new HelpText("WhatAnniversaryOnTodayA1", Markup: true)]),
                new HelpEntry("why-today-ask-if-plant", "WhyTodayAskIfPlant", "flags-and-photos",
                    [
                        new HelpText("WhyTodayAskIfPlantA1", Markup: true)
                    ], Related: ["flag-something-later"]),
                new HelpEntry("notifications", "GetNotificationEachDay", "notifications-and-calendar",
                    [
                        new HelpText("GetNotificationEachDayA1", Markup: true),
                        new HelpText("GetNotificationEachDayA2")
                    ], Needs: HelpAvailability.AccountAvailable),
                new HelpEntry("why-didnt-notification-come", "WhyDidnTNotificationCome", "notifications-and-calendar",
                    [
                        new HelpText("WhyDidnTNotificationComeA1", Markup: true)
                    ], Needs: HelpAvailability.AccountAvailable),
                new HelpEntry("notifications-on-iphone", "NotificationsOnIPhone", "notifications-and-calendar",
                    [
                        new HelpText("NotificationsOnIPhoneA1", Markup: true)
                    ], Needs: HelpAvailability.AccountAvailable),
                new HelpEntry("will-tell-me-water", "WillTellMeWater", "notifications-and-calendar", [new HelpText("WillTellMeWaterA1")], Needs: HelpAvailability.AccountAvailable),
                new HelpEntry("calendar", "HelpCanISee", "notifications-and-calendar",
                    [
                        new HelpText("HelpCanISeeA1", Markup: true),
                        new HelpText("HelpCanISeeA2")
                    ], Source: HelpSource.Calendar, Needs: HelpAvailability.AccountAvailable),
                new HelpEntry("help-who", "HelpWho", "notifications-and-calendar",
                    [
                        new HelpText("HelpWhoA1", Markup: true)
                    ], Source: HelpSource.Calendar, Needs: HelpAvailability.AccountAvailable),
            ]),
        new HelpTopic("care", "TopicCare", "LeadCare", HelpBand.Everyday,
            [new HelpGroup("logging-care", "GroupLoggingCare"), new HelpGroup("reminders", "GroupReminders"), new HelpGroup("water-light-and-weather", "GroupWaterLightAndWeather"), new HelpGroup("what-it-likes", "GroupWhatItLikes")],
            [
                new HelpEntry("log-without-opening-plant", "LogWithoutOpeningPlant", "logging-care",
                    [
                        new HelpText("LogWithoutOpeningPlantA1", Markup: true)
                    ], Related: ["log-watering-feeding"]),
                new HelpEntry("log-watering-feeding", "LogWateringFeeding", "logging-care",
                    [
                        new HelpText("LogWateringFeedingA1", Markup: true)
                    ], Related: ["logged-care-wrong-fix", "log-without-opening-plant"]),
                new HelpEntry("logged-care-wrong-fix", "LoggedCareWrongFix", "logging-care", [new HelpText("LoggedCareWrongFixA1", Markup: true)], Related: ["log-watering-feeding"]),
                new HelpEntry("own-kinds-of-care", "LogCareAppDoesnT", "logging-care", [new HelpText("LogCareAppDoesnTA1", Markup: true)]),
                new HelpEntry("care-intervals", "AppRemindMeFeedOr", "reminders",
                    [
                        new HelpText("AppRemindMeFeedOrA1", Markup: true),
                        new HelpText("AppRemindMeFeedOrA2", Markup: true),
                        new HelpText("AppRemindMeFeedOrA3")
                    ], Related: ["watering-reminder-work"], Opens: [new HelpOpen("care-intervals", "OpenCareIntervals")]),
                new HelpEntry("watering-reminder-work", "WateringReminderWork", "reminders",
                    [
                        new HelpText("WateringReminderWorkA1", Markup: true),
                        new HelpText("WateringReminderWorkA2", Markup: true),
                        new HelpText("WateringReminderWorkA3", Markup: true)
                    ], Related: ["care-intervals"]),
                new HelpEntry("reminder-know-about-seasons-grow", "ReminderKnowAboutSeasonsGrow", "reminders", [new HelpText("ReminderKnowAboutSeasonsGrowA1")]),
                new HelpEntry("why-today-say-empty-outer", "WhyTodaySayEmptyOuter", "reminders", [new HelpText("WhyTodaySayEmptyOuterA1", Markup: true)]),
                new HelpEntry("still-wet-with-no-meter", "StillWetNoMeterOn", "water-light-and-weather", [new HelpText("StillWetNoMeterOnA1", Markup: true)], Guides: [GuideBook.Wick]),
                new HelpEntry("water-at-reading", "WaterAtReading", "water-light-and-weather", [new HelpText("WaterAtReadingA1", Markup: true)]),
                new HelpEntry("keep-track-semi-hydro-reservoir", "KeepTrackSemiHydroReservoir", "water-light-and-weather",
                    [
                        new HelpText("KeepTrackSemiHydroReservoirA1", Markup: true),
                        new HelpText("KeepTrackSemiHydroReservoirA2", Markup: true)
                    ], Guides: [GuideBook.SemiHydro]),
                new HelpEntry("keep-track-plant-moving-leca", "KeepTrackPlantMovingLECA", "water-light-and-weather", [new HelpText("KeepTrackPlantMovingLECAA1", Markup: true)]),
                new HelpEntry("light-setting-for", "LightSettingFor", "water-light-and-weather", [new HelpText("LightSettingForA1", Markup: true)]),
                new HelpEntry("cold-night", "ColdNight", "water-light-and-weather", [new HelpText("ColdNightA1", Markup: true)]),
                new HelpEntry("frost", "Frost", "water-light-and-weather", [new HelpText("FrostA1", Markup: true)]),
                new HelpEntry("daylight", "Daylight", "water-light-and-weather", [new HelpText("DaylightA1", Markup: true)]),
                new HelpEntry("what-it-likes", "LikesFor", "what-it-likes",
                    [
                        new HelpText("LikesForA1", Markup: true),
                        new HelpText("LikesForA2", Markup: true),
                        new HelpText("LikesForA3"),
                        new HelpText("LikesForA4")
                    ], Related: ["care-suggestions"]),
                new HelpEntry("care-suggestions", "WhereSuggestionsForPlantLikes", "what-it-likes",
                    [
                        new HelpText("WhereSuggestionsForPlantLikesA1", Markup: true)
                    ], Related: ["what-it-likes"]),
                new HelpEntry("toxic-to-pets", "PlantToxicCatOrDog", "what-it-likes", [new HelpText("PlantToxicCatOrDogA1", Markup: true)]),
                new HelpEntry("flowering", "KeepTrackWhenPlantFlowers", "what-it-likes", [new HelpText("KeepTrackWhenPlantFlowersA1", Markup: true)]),
                new HelpEntry("flowering-calendar-show", "FloweringCalendarShow", "what-it-likes", [new HelpText("FloweringCalendarShowA1", Markup: true)]),
                new HelpEntry("variegated", "FollowVariegatedPlant", "what-it-likes", [new HelpText("FollowVariegatedPlantA1", Markup: true)]),
                new HelpEntry("tags-for", "TagsFor", "what-it-likes", [new HelpText("TagsForA1")]),
            ]),
        new HelpTopic("plants", "TopicPlants", "LeadPlants", HelpBand.Everyday,
            [new HelpGroup("adding-and-importing", "GroupAddingAndImporting"), new HelpGroup("finding-and-sorting", "GroupFindingAndSorting"), new HelpGroup("pots-status-and-tidy-up", "GroupPotsStatusAndTidyUp"), new HelpGroup("printing-and-labels", "GroupPrintingAndLabels")],
            [
                new HelpEntry("add-lot-plants-at-once", "AddLotPlantsAtOnce", "adding-and-importing", [new HelpText("AddLotPlantsAtOnceA1", Markup: true)]),
                new HelpEntry("identify-from-photo", "IdentifyFromPhoto", "adding-and-importing",
                    [
                        new HelpText("IdentifyFromPhotoA1", Markup: true),
                        new HelpText("IdentifyFromPhotoA2")
                    ]),
                new HelpEntry("bring-plants-from-spreadsheet", "BringPlantsFromSpreadsheet", "adding-and-importing", [new HelpText("BringPlantsFromSpreadsheetA1", Markup: true)]),
                new HelpEntry("bring-propagations-from-spreadsheet", "BringPropagationsFromSpreadsheet", "adding-and-importing",
                    [
                        new HelpText("BringPropagationsFromSpreadsheetA1", Markup: true)
                    ]),
                new HelpEntry("add-field-app-doesnt", "AddFieldAppDoesnT", "adding-and-importing",
                    [
                        new HelpText("AddFieldAppDoesnTA1", Markup: true)
                    ], Related: ["where-note-tissue-culture-seed"]),
                new HelpEntry("where-note-tissue-culture-seed", "WhereNoteTissueCultureSeed", "adding-and-importing",
                    [
                        new HelpText("WhereNoteTissueCultureSeedA1", Markup: true)
                    ], Related: ["add-field-app-doesnt"]),
                new HelpEntry("find-plant-long-list", "FindPlantLongList", "finding-and-sorting", [new HelpText("FindPlantLongListA1")]),
                new HelpEntry("save-filter-often", "SaveFilterOften", "finding-and-sorting", [new HelpText("SaveFilterOftenA1")]),
                new HelpEntry("many-plants-have-each-kind", "ManyPlantsHaveEachKind", "finding-and-sorting", [new HelpText("ManyPlantsHaveEachKindA1", Markup: true)]),
                new HelpEntry("select-range", "SelectRange", "finding-and-sorting", [new HelpText("SelectRangeA1", Markup: true)]),
                new HelpEntry("keep-plant-at-top-list", "KeepPlantAtTopList", "finding-and-sorting", [new HelpText("KeepPlantAtTopListA1")]),
                new HelpEntry("sort-plant-list", "SortPlantList", "finding-and-sorting", [new HelpText("SortPlantListA1", Markup: true)]),
                new HelpEntry("see-plants-as-photos-or-a-list", "SeePlantsAsPhotosOr", "finding-and-sorting", [new HelpText("SeePlantsAsPhotosOrA1")]),
                new HelpEntry("collection-numbers", "CollectionNumber", "finding-and-sorting", [new HelpText("CollectionNumberA1", Markup: true)]),
                new HelpEntry("keep-several-plants-one-pot", "KeepSeveralPlantsOnePot", "pots-status-and-tidy-up",
                    [
                        new HelpText("KeepSeveralPlantsOnePotA1"),
                        new HelpText("KeepSeveralPlantsOnePotA2", Markup: true),
                        new HelpText("KeepSeveralPlantsOnePotA3", Markup: true)
                    ]),
                new HelpEntry("why-pot-up-say-pot", "WhyPotUpSayPot", "pots-status-and-tidy-up", [new HelpText("WhyPotUpSayPotA1", Markup: true)]),
                new HelpEntry("have-two-same-plant-type", "HaveTwoSamePlantType", "pots-status-and-tidy-up",
                    [
                        new HelpText("HaveTwoSamePlantTypeA1", Markup: true),
                        new HelpText("HaveTwoSamePlantTypeA2")
                    ]),
                new HelpEntry("dormant-quarantine-mean", "DormantQuarantineMean", "pots-status-and-tidy-up", [new HelpText("DormantQuarantineMeanA1", Markup: true)]),
                new HelpEntry("when-a-plant-dies", "HappensWhenPlantDiesOr", "pots-status-and-tidy-up",
                    [
                        new HelpText("HappensWhenPlantDiesOrA1", Markup: true),
                        new HelpText("HappensWhenPlantDiesOrA2")
                    ]),
                new HelpEntry("delete-plant", "DeletePlantByMistake", "pots-status-and-tidy-up", [new HelpText("DeletePlantByMistakeA1", Markup: true)], Related: ["recently-removed"]),
                new HelpEntry("recently-removed", "RemovedByMistake", "pots-status-and-tidy-up",
                    [
                        new HelpText("RemovedByMistakeA1", Markup: true)
                    ], Related: ["delete-plant", "tidy-up"]),
                new HelpEntry("tidy-up", "TidyUp", "pots-status-and-tidy-up", [new HelpText("TidyUpA1", Markup: true)], Related: ["stocktake", "recently-removed"], Opens: [new HelpOpen("settings/tidy-up", "OpenTidyUp")]),
                new HelpEntry("stocktake", "Stocktake", "pots-status-and-tidy-up",
                    [
                        new HelpText("StocktakeA1", Markup: true),
                        new HelpText("StocktakeA2", Markup: true)
                    ], Related: ["tidy-up"]),
                new HelpEntry("plant-story", "PrintStory", "printing-and-labels", [new HelpText("PrintStoryA1", Markup: true), new HelpText("PrintStoryA2", Markup: true)]),
                new HelpEntry("describe-plant", "DescribePlant", "printing-and-labels", [new HelpText("DescribePlantA1", Markup: true), new HelpText("DescribePlantA2", Markup: true)]),
                new HelpEntry("catalogue", "PrintCatalogue", "printing-and-labels", [new HelpText("PrintCatalogueA1", Markup: true), new HelpText("PrintCatalogueA2", Markup: true)]),
                new HelpEntry("labels", "PrintLabels", "printing-and-labels",
                    [
                        new HelpText("PrintLabelsA1", Markup: true),
                        new HelpText("PrintLabelsA2", Markup: true),
                        new HelpText("PrintLabelsA3")
                    ], Related: ["label-qr"], Opens: [new HelpOpen("labels", "OpenLabels")]),
                new HelpEntry("label-qr", "LabelQr", "printing-and-labels",
                    [
                        new HelpText("LabelQrA1", Markup: true),
                        new HelpText("LabelQrA2", Markup: true),
                        new HelpText("LabelQrA3", Markup: true)
                    ], Related: ["labels"]),
                new HelpEntry("plant-link", "PlantLink", "printing-and-labels", [new HelpText("PlantLinkA1", Markup: true), new HelpText("PlantLinkA2")]),
            ]),
        new HelpTopic("rooms", "TopicRoomsLightMaps", "LeadRooms", HelpBand.Everyday,
            [new HelpGroup("rooms-and-spots", "GroupRoomsAndSpots"), new HelpGroup("the-map", "GroupTheMap"), new HelpGroup("light-and-readings", "GroupLightAndReadings")],
            [
                new HelpEntry("rooms-spots-work", "RoomsSpotsWork", "rooms-and-spots", [new HelpText("RoomsSpotsWorkA1")], Opens: [new HelpOpen("rooms", "OpenRooms")]),
                new HelpEntry("room-page", "RoomPage", "rooms-and-spots", [new HelpText("RoomPageA1", Markup: true)]),
                new HelpEntry("home-map", "HomeMap", "the-map",
                    [
                        new HelpText("HomeMapA1", Markup: true),
                        new HelpText("HomeMapA2", Markup: true),
                        new HelpText("HomeMapA3", Markup: true),
                        new HelpText("HomeMapA4", Markup: true)
                    ], Related: ["map-colours"], Opens: [new HelpOpen("map", "OpenMap")]),
                new HelpEntry("map-colours", "MapColours", "the-map",
                    [
                        new HelpText("MapColoursA1", Markup: true),
                        new HelpText("MapColoursA2", Markup: true),
                        new HelpText("MapColoursA3", Markup: true),
                        new HelpText("MapColoursA4", Markup: true)
                    ], Related: ["home-map"]),
                new HelpEntry("moving-house", "MovingHouse", "the-map",
                    [
                        new HelpText("MovingHouseA1", Markup: true),
                        new HelpText("MovingHouseA2", Markup: true),
                        new HelpText("MovingHouseA3", Markup: true)
                    ]),
                new HelpEntry("spot-history", "SpotHistory", "light-and-readings", [new HelpText("SpotHistoryA1", Markup: true)]),
                new HelpEntry("readings-keep", "ReadingsKeep", "light-and-readings", [new HelpText("ReadingsKeepA1")]),
                new HelpEntry("light-guess", "LightGuess", "light-and-readings", [new HelpText("LightGuessA1")]),
                new HelpEntry("grow-lights", "GrowLights", "light-and-readings", [new HelpText("GrowLightsA1", Markup: true)], Related: ["lamp-distance"]),
                new HelpEntry("lamp-distance", "LampDistance", "light-and-readings", [new HelpText("LampDistanceA1", Markup: true)], Related: ["grow-lights", "plant-cabinet"], Opens: [new HelpOpen("cabinet", "OpenPlantCabinet")]),
                new HelpEntry("plant-cabinet", "PlantCabinet", "light-and-readings", [new HelpText("PlantCabinetA1", Markup: true)], Related: ["lamp-distance"], Opens: [new HelpOpen("cabinet", "OpenPlantCabinet")]),
                new HelpEntry("window-direction", "WindowDirection", "light-and-readings", [new HelpText("WindowDirectionA1", Markup: true)]),
                new HelpEntry("light-check", "LightCheck", "light-and-readings", [new HelpText("LightCheckA1", Markup: true)]),
                new HelpEntry("winter-light", "WinterLight", "light-and-readings", [new HelpText("WinterLightA1", Markup: true)]),
            ]),
        new HelpTopic("history", "TopicHistory", "LeadHistory", HelpBand.Everyday,
            [new HelpGroup("photos-and-history", "GroupPhotosAndHistory"), new HelpGroup("adding-photos", "GroupAddingPhotos"), new HelpGroup("comparing-photos", "GroupComparingPhotos"), new HelpGroup("shelves", "GroupShelves")],
            [
                new HelpEntry("on-plants-page", "OnPlantSPage", "photos-and-history", [new HelpText("OnPlantSPageA1", Markup: true)]),
                new HelpEntry("before-you-got", "BeforeYouGot", "photos-and-history", [new HelpText("BeforeYouGotA1", Markup: true)]),
                new HelpEntry("fix-note-with-wrong-date", "FixNoteWithWrongDate", "photos-and-history", [new HelpText("FixNoteWithWrongDateA1", Markup: true)]),
                new HelpEntry("note-come-back-next-year", "NoteComeBackNextYear", "photos-and-history", [new HelpText("NoteComeBackNextYearA1", Markup: true)]),
                new HelpEntry("speak-note-instead-typing", "SpeakNoteInsteadTyping", "photos-and-history", [new HelpText("SpeakNoteInsteadTypingA1")]),
                new HelpEntry("link-to-another-plant-in-note", "LinkToAnotherPlantInNote", "photos-and-history", [new HelpText("LinkToAnotherPlantInNoteA1", Markup: true)]),
                new HelpEntry("reference-photos", "ReferencePhoto", "adding-photos", [new HelpText("ReferencePhotoA1", Markup: true)], Related: ["describe-photo"]),
                new HelpEntry("describe-photo", "DescribePhoto", "adding-photos", [new HelpText("DescribePhotoA1", Markup: true)], Related: ["reference-photos"]),
                new HelpEntry("photos-from-computer", "PhotosFromComputer", "adding-photos", [new HelpText("PhotosFromComputerA1", Markup: true)]),
                new HelpEntry("add-photos", "AddPhotosFromGallery", "adding-photos",
                    [
                        new HelpText("AddPhotosFromGalleryA1", Markup: true),
                        new HelpText("AddPhotosFromGalleryA2", Markup: true),
                        new HelpText("AddPhotosFromGalleryA3", Markup: true)
                    ]),
                new HelpEntry("add-old-photos-from-before", "AddOldPhotosFromBefore", "adding-photos",
                    [
                        new HelpText("AddOldPhotosFromBeforeA1", Markup: true),
                        new HelpText("AddOldPhotosFromBeforeA2", Markup: true),
                        new HelpText("AddOldPhotosFromBeforeA3", Markup: true)
                    ]),
                new HelpEntry("add-photos-from-google-photos", "AddPhotosFromGooglePhotos", "adding-photos", [new HelpText("AddPhotosFromGooglePhotosA1", Markup: true)]),
                new HelpEntry("attach-files", "AttachFile", "adding-photos", [new HelpText("AttachFileA1", Markup: true), new HelpText("AttachFileA2")]),
                new HelpEntry("same-angle", "SameAngle", "comparing-photos",
                    [
                        new HelpText("SameAngleA1", Markup: true),
                        new HelpText("SameAngleA2", Markup: true),
                        new HelpText("SameAngleA3", Markup: true)
                    ], Related: ["compare-photos"]),
                new HelpEntry("compare-photos", "ComparePhotos", "comparing-photos",
                    [
                        new HelpText("ComparePhotosA1", Markup: true),
                        new HelpText("ComparePhotosA2", Markup: true)
                    ], Related: ["same-angle"]),
                new HelpEntry("mark-up-photos", "PointOutOnPhoto", "comparing-photos",
                    [
                        new HelpText("PointOutOnPhotoA1", Markup: true),
                        new HelpText("PointOutOnPhotoA2", Markup: true)
                    ]),
                new HelpEntry("growth", "TrackGrowth", "comparing-photos", [new HelpText("TrackGrowthA1", Markup: true), new HelpText("TrackGrowthA2", Markup: true)]),
                new HelpEntry("change-photo-at-top-or", "ChangePhotoAtTopOr", "comparing-photos", [new HelpText("ChangePhotoAtTopOrA1", Markup: true)]),
                new HelpEntry("shelf-photos", "WhatShelfPhoto", "shelves", [new HelpText("WhatShelfPhotoA1", Markup: true)], Opens: [new HelpOpen("shelf", "OpenShelf")]),
                new HelpEntry("mark-plants-in-shelf-photo", "MarkPlantsInShelfPhoto", "shelves", [new HelpText("MarkPlantsInShelfPhotoA1", Markup: true)]),
                new HelpEntry("shelf-photo-plant-gone", "ShelfPhotoPlantGone", "shelves", [new HelpText("ShelfPhotoPlantGoneA1")]),
            ]),
        new HelpTopic("propagations", "TopicPropagations", "LeadPropagations", HelpBand.PropagationAndPests,
            [new HelpGroup("starting", "GroupStarting"), new HelpGroup("mediums", "GroupMediums"), new HelpGroup("seeds-and-crosses", "GroupSeedsAndCrosses"), new HelpGroup("results", "GroupResults")],
            [
                new HelpEntry("start-one", "StartOne", "starting",
                    [
                        new HelpText("StartOneA1", Markup: true),
                        new HelpText("StartOneA2", Markup: true),
                        new HelpText("StartOneA3", Markup: true)
                    ], Guides: [GuideBook.Cutting], Related: ["stages-mean"]),
                new HelpEntry("cutting-came-from-someone-else", "CuttingCameFromSomeoneElse", "starting",
                    [
                        new HelpText("CuttingCameFromSomeoneElseA1", Markup: true),
                        new HelpText("CuttingCameFromSomeoneElseA2", Markup: true)
                    ]),
                new HelpEntry("stages-mean", "StagesMean", "starting",
                    [
                        new HelpText("StagesMeanA1", Markup: true),
                        new HelpText("StagesRootTiming"),
                        new HelpText("StagesMeanA2", Markup: true),
                        new HelpText("StagesMeanA3"),
                        new HelpText("StagesMeanA4", Markup: true)
                    ], Related: ["start-one", "ready-by"]),
                new HelpEntry("if-have-several-cuttings-one", "IfHaveSeveralCuttingsOne", "starting",
                    [
                        new HelpText("IfHaveSeveralCuttingsOneA1"),
                        new HelpText("IfHaveSeveralCuttingsOneA2", Markup: true)
                    ]),
                new HelpEntry("line-about-recent-changes-under", "LineAboutRecentChangesUnder", "starting", [new HelpText("LineAboutRecentChangesUnderA1", Markup: true)]),
                new HelpEntry("leca-pon-sphagnum-corm-riser", "LECAPONSphagnumCormRiser", "mediums",
                    [
                        new HelpExplanation("LECAPONSphagnumCormRiserA1", GrowingMedium.Leca),
                        new HelpExplanation("LECAPONSphagnumCormRiserA2", GrowingMedium.Pon),
                        new HelpExplanation("LECAPONSphagnumCormRiserA3", GrowingMedium.Sphagnum),
                        new HelpExplanation("LECAPONSphagnumCormRiserA4", GrowingMedium.CormRiser),
                        new HelpExplanation("LECAPONSphagnumCormRiserA5", Type: PropagationType.AirLayer)
                    ], Guides: [GuideBook.Cutting, GuideBook.SemiHydro]),
                new HelpEntry("compare-mediums-like-water-perlite", "CompareMediumsLikeWaterPerlite", "mediums",
                    [
                        new HelpText("CompareMediumsLikeWaterPerliteA1", Markup: true),
                        new HelpText("CompareMediumsLikeWaterPerliteA2")
                    ], Guides: [GuideBook.Cutting]),
                new HelpEntry("should-let-cut-end-dry", "ShouldLetCutEndDry", "mediums", [new HelpText("ShouldLetCutEndDryA1", Markup: true)], Guides: [GuideBook.Cutting]),
                new HelpEntry("water-change-reminder", "WaterChangeReminder", "mediums", [new HelpText("WaterChangeReminderA1", Markup: true)], Guides: [GuideBook.Cutting]),
                new HelpEntry("log-watering-on-propagation", "LogWateringOnPropagation", "mediums",
                    [
                        new HelpText("LogWateringOnPropagationA1", Markup: true),
                        new HelpText("LogWateringOnPropagationA2")
                    ]),
                new HelpEntry("track-seeds", "TrackSeeds", "seeds-and-crosses", [new HelpText("TrackSeedsA1", Markup: true)]),
                new HelpEntry("record-cross", "RecordCross", "seeds-and-crosses", [new HelpText("RecordCrossA1", Markup: true), new HelpText("RecordCrossA2")], Related: ["traits"]),
                new HelpEntry("seed-lot", "SeedLot", "seeds-and-crosses",
                    [
                        new HelpText("SeedLotA1", Markup: true),
                        new HelpText("SeedLotA2", Markup: true)
                    ], Related: ["germination-test"]),
                new HelpEntry("germination-test", "GerminationTest", "seeds-and-crosses",
                    [
                        new HelpText("GerminationTestA1", Markup: true),
                        new HelpText("GerminationTestA2")
                    ], Related: ["seed-lot"]),
                new HelpEntry("pollen-store", "PollenStore", "seeds-and-crosses", [new HelpText("PollenStoreA1", Markup: true)]),
                new HelpEntry("pollen-today", "PollenToday", "seeds-and-crosses", [new HelpText("PollenTodayA1", Markup: true)]),
                new HelpEntry("traits", "Traits", "seeds-and-crosses", [new HelpText("TraitsA1", Markup: true)], Related: ["record-cross"]),
                new HelpEntry("hybrid-parents", "HybridParents", "seeds-and-crosses", [new HelpText("HybridParentsA1", Markup: true)]),
                new HelpEntry("not-sure-which-parent", "NotSureWhichParent", "seeds-and-crosses", [new HelpText("NotSureWhichParentA1", Markup: true)]),
                new HelpEntry("wild-material", "WildMaterial", "seeds-and-crosses", [new HelpText("WildMaterialA1", Markup: true)]),
                new HelpEntry("family-tree-work", "FamilyTreeWork", "seeds-and-crosses", [new HelpText("FamilyTreeWorkA1", Markup: true)]),
                new HelpEntry("on-results-page", "OnResultsPage", "results",
                    [
                        new HelpText("OnResultsPageA1", Markup: true),
                        new HelpText("OnResultsPageA2"),
                        new HelpText("OnResultsPageA3"),
                        new HelpText("OnResultsPageA4")
                    ], Guides: [GuideBook.Cutting], Opens: [new HelpOpen("propagations/results", "OpenResults")]),
                new HelpEntry("failed-differed", "FailedDiffered", "results", [new HelpText("FailedDifferedA1")]),
                new HelpEntry("ready-by", "ReadyBy", "results", [new HelpText("ReadyByA1", Markup: true)], Guides: [GuideBook.Cutting], Related: ["stages-mean"]),
                new HelpEntry("pot-up", "PotUp", "results",
                    [
                        new HelpText("PotUpA1", Markup: true),
                        new HelpText("PotUpA2", Markup: true)
                    ], Guides: [GuideBook.SemiHydro], Related: ["pup-already-has-roots-propagation"]),
                new HelpEntry("pup-already-has-roots-propagation", "PupAlreadyHasRootsPropagation", "results",
                    [
                        new HelpText("PupAlreadyHasRootsPropagationA1", Markup: true)
                    ], Related: ["pot-up"]),
                new HelpEntry("keep-or-pass", "KeepOrPass", "results", [new HelpText("KeepOrPassA1", Markup: true), new HelpText("KeepOrPassA2", Markup: true)]),
                new HelpEntry("give-away-cutting-before-has", "GiveAwayCuttingBeforeHas", "results", [new HelpText("GiveAwayCuttingBeforeHasA1", Markup: true)], Guides: [GuideBook.Cutting]),
            ]),
        new HelpTopic("pests", "TopicPestsProblems", "LeadPests", HelpBand.PropagationAndPests,
            [new HelpGroup("cases", "GroupCases"), new HelpGroup("problems", "GroupProblems"), new HelpGroup("treatment", "GroupTreatment")],
            [
                new HelpEntry("pest-case", "PestCase", "cases", [new HelpText("PestCaseA1", Markup: true)], Guides: [GuideBook.CheckingForPests], Opens: [new HelpOpen("pests", "OpenPests")]),
                new HelpEntry("change-case-plants", "ChangeCasePlants", "cases", [new HelpText("ChangeCasePlantsA1", Markup: true)]),
                new HelpEntry("pest-case-photos", "PestCasePhotos", "cases", [new HelpText("PestCasePhotosA1")]),
                new HelpEntry("where-pests-when-have-nothing", "WherePestsWhenHaveNothing", "cases", [new HelpText("WherePestsWhenHaveNothingA1", Markup: true)]),
                new HelpEntry("about-plants-that-were-outside", "AboutPlantsThatWereOutside", "cases", [new HelpText("AboutPlantsThatWereOutsideA1")]),
                new HelpEntry("something-wrong-with-a-plant", "SomethingSWrongWithPlant", "problems",
                    [
                        new HelpText("SomethingSWrongWithPlantA1", Markup: true)
                    ], Guides: [GuideBook.CheckingForPests]),
                new HelpEntry("what-could-it-be", "WhatCouldItBe", "problems", [new HelpText("WhatCouldItBeA1", Markup: true)], Guides: [GuideBook.CheckingForPests]),
                new HelpEntry("difference-between-a-problem-and-a-pest", "SDifferenceBetweenProblemPest", "problems", [new HelpText("SDifferenceBetweenProblemPestA1")]),
                new HelpEntry("lead-up-on-problem", "LeadUpOnProblem", "problems", [new HelpText("LeadUpOnProblemA1")], Guides: [GuideBook.CheckingForPests]),
                new HelpEntry("look-again", "LookAgain", "problems", [new HelpText("LookAgainA1", Markup: true)], Guides: [GuideBook.CheckingForPests]),
                new HelpEntry("will-app-tell-me", "WillAppTellMeS", "problems", [new HelpText("WillAppTellMeSA1")]),
                new HelpEntry("check-plant-without-opening-case", "CheckPlantWithoutOpeningCase", "treatment",
                    [
                        new HelpText("CheckPlantWithoutOpeningCaseA1", Markup: true)
                    ], Guides: [GuideBook.CheckingForPests]),
                new HelpEntry("check-neighbours-mean", "CheckNeighboursMean", "treatment", [new HelpText("CheckNeighboursMeanA1", Markup: true)]),
                new HelpEntry("difference-between-treating-watching", "DifferenceBetweenTreatingWatching", "treatment",
                    [
                        new HelpText("DifferenceBetweenTreatingWatchingA1", Markup: true)
                    ]),
                new HelpEntry("know-when-case-over", "KnowWhenCaseOver", "treatment", [new HelpText("KnowWhenCaseOverA1", Markup: true)]),
                new HelpEntry("sticky-trap-counts", "StickyTrapCounts", "treatment", [new HelpText("StickyTrapCountsA1", Markup: true)], Guides: [GuideBook.CheckingForPests]),
            ]),
        new HelpTopic("supplies", "TopicSupplies", "LeadSupplies", HelpBand.PropagationAndPests,
            [new HelpGroup("pots", "GroupPots"), new HelpGroup("mixes-and-feeds", "GroupMixesAndFeeds"), new HelpGroup("stock-and-recipes", "GroupStockAndRecipes")],
            [
                new HelpEntry("nursery-pots-outer-pots", "NurseryPotsOuterPots", "pots", [new HelpText("NurseryPotsOuterPotsA1")], Opens: [new HelpOpen("pots", "OpenPots")]),
                new HelpEntry("pot-fit", "PotFit", "pots", [new HelpText("PotFitA1")]),
                new HelpEntry("measure-pot", "MeasurePot", "pots", [new HelpText("MeasurePotA1", Markup: true)]),
                new HelpEntry("tell-similar-pots-apart", "TellSimilarPotsApart", "pots", [new HelpText("TellSimilarPotsApartA1", Markup: true)]),
                new HelpEntry("have-fill-pots-soil-mixes", "HaveFillPotsSoilMixes", "pots", [new HelpText("HaveFillPotsSoilMixesA1")], Guides: [GuideBook.Mixing]),
                new HelpEntry("with-soil-mix", "WithSoilMix", "mixes-and-feeds", [new HelpText("WithSoilMixA1")], Guides: [GuideBook.Mixing], Opens: [new HelpOpen("soil-mixes", "OpenSoilMixes")]),
                new HelpEntry("soil-batch", "SoilBatch", "mixes-and-feeds", [new HelpText("SoilBatchA1")], Guides: [GuideBook.Mixing]),
                new HelpEntry("mixed-can", "MixedCan", "mixes-and-feeds", [new HelpText("MixedCanA1")]),
                new HelpEntry("difference-between-product-feed", "DifferenceBetweenProductFeed", "mixes-and-feeds", [new HelpText("DifferenceBetweenProductFeedA1")]),
                new HelpEntry("feed-go-with-every-watering", "FeedGoWithEveryWatering", "mixes-and-feeds", [new HelpText("FeedGoWithEveryWateringA1", Markup: true)]),
                new HelpEntry("opened-use-by", "OpenedUseBy", "mixes-and-feeds", [new HelpText("OpenedUseByA1", Markup: true)]),
                new HelpEntry("note-product", "NoteProduct", "mixes-and-feeds", [new HelpText("NoteProductA1")]),
                new HelpEntry("supplies-stock-shopping", "SuppliesStockShopping", "stock-and-recipes", [new HelpText("SuppliesStockShoppingA1")]),
                new HelpEntry("treatment-recipes", "TreatmentRecipes", "stock-and-recipes", [new HelpText("TreatmentRecipesA1", Markup: true)], Guides: [GuideBook.CheckingForPests]),
                new HelpEntry("follow-set-treatments-like-spraying", "FollowSetTreatmentsLikeSpraying", "stock-and-recipes",
                    [
                        new HelpText("FollowSetTreatmentsLikeSprayingA1", Markup: true),
                        new HelpText("FollowSetTreatmentsLikeSprayingA2", Markup: true),
                        new HelpText("FollowSetTreatmentsLikeSprayingA3")
                    ]),
                new HelpEntry("days-before-eating", "DaysBeforeEating", "stock-and-recipes", [new HelpText("DaysBeforeEatingA1", Markup: true)]),
            ]),
        new HelpTopic("names", "TopicNames", "LeadNames", HelpBand.More,
            [new HelpGroup("botanical-names", "GroupBotanicalNames"), new HelpGroup("your-own-names", "GroupYourOwnNames")],
            [
                new HelpEntry("genus-species-cultivar", "GenusSpeciesCultivar", "botanical-names",
                    [
                        new HelpText("GenusSpeciesCultivarA1", Markup: true)
                    ], Related: ["name-under-plants-botanical"]),
                new HelpEntry("name-not-in-the-list", "WriteDownNameMNot", "botanical-names", [new HelpText("WriteDownNameMNotA1", Markup: true)]),
                new HelpEntry("name-under-plants-botanical", "NameUnderPlantSBotanical", "botanical-names",
                    [
                        new HelpText("NameUnderPlantSBotanicalA1", Markup: true)
                    ], Related: ["genus-species-cultivar"]),
                new HelpEntry("where-family-and-native-come-from", "WhereFamilyAndNativeComeFrom", "botanical-names", [new HelpText("WhereFamilyAndNativeComeFromA1")]),
                new HelpEntry("browse-dictionary", "BrowseDictionary", "botanical-names", [new HelpText("BrowseDictionaryA1", Markup: true)], Opens: [new HelpOpen("dictionary", "OpenDictionary")]),
                new HelpEntry("species-facts", "SpeciesFacts", "botanical-names", [new HelpText("SpeciesFactsA1")]),
                new HelpEntry("yours-part", "YoursPart", "your-own-names", [new HelpText("YoursPartA1")]),
                new HelpEntry("name-note", "NameNote", "your-own-names", [new HelpText("NameNoteA1")], Related: ["name-check"]),
                new HelpEntry("name-check", "NameCheck", "your-own-names", [new HelpText("NameCheckA1", Markup: true)], Related: ["name-note"]),
            ]),
        new HelpTopic("buying", "TopicBuying", "LeadBuying", HelpBand.More,
            [new HelpGroup("wishlist", "GroupWishlist"), new HelpGroup("orders", "GroupOrders"), new HelpGroup("sellers-and-money", "GroupSellersAndMoney")],
            [
                new HelpEntry("wishlist", "KeepListPlantsWant", "wishlist", [new HelpText("KeepListPlantsWantA1", Markup: true)], Related: ["happens-when-get-plant-from", "money"], Opens: [new HelpOpen("wishlist", "OpenWishlist")]),
                new HelpEntry("happens-when-get-plant-from", "HappensWhenGetPlantFrom", "wishlist", [new HelpText("HappensWhenGetPlantFromA1", Markup: true)], Related: ["wishlist"]),
                new HelpEntry("check-wishlist-while-m-out", "CheckWishlistWhileMOut", "wishlist", [new HelpText("CheckWishlistWhileMOutA1", Markup: true)]),
                new HelpEntry("orders", "KeepTrackPlantsOrdered", "orders", [new HelpText("KeepTrackPlantsOrderedA1", Markup: true)], Related: ["happens-when-unpack-order", "money"], Opens: [new HelpOpen("orders", "OpenOrders")]),
                new HelpEntry("happens-when-unpack-order", "HappensWhenUnpackOrder", "orders", [new HelpText("HappensWhenUnpackOrderA1", Markup: true)], Related: ["orders"]),
                new HelpEntry("sellers", "WhereKeepTrackWherePlants", "sellers-and-money", [new HelpText("WhereKeepTrackWherePlantsA1", Markup: true)]),
                new HelpEntry("money", "SeeWhatSpent", "sellers-and-money", [new HelpText("SeeWhatSpentA1", Markup: true)], Related: ["orders", "wishlist"], Opens: [new HelpOpen("money", "OpenMoney")]),
            ]),
        new HelpTopic("sharing", "TopicSharing", "LeadSharing", HelpBand.More,
            [new HelpGroup("sharing-a-collection", "GroupSharingACollection"), new HelpGroup("swaps-and-promises", "GroupSwapsAndPromises"), new HelpGroup("sharing-a-plant", "GroupSharingAPlant"), new HelpGroup("your-public-page", "GroupYourPublicPage")],
            [
                new HelpEntry("share-collection", "ShareCollection", "sharing-a-collection",
                    [
                        new HelpText("ShareCollectionA1", Markup: true)
                    ], Needs: HelpAvailability.AccountAvailable, Related: ["collection-roles", "who-sees-name", "who-see-plants"]),
                new HelpEntry("collection-roles", "CollectionRoles", "sharing-a-collection",
                    [
                        new HelpText("CollectionRolesA1", Markup: true)
                    ], Needs: HelpAvailability.AccountAvailable, Related: ["share-collection", "who-sees-name"]),
                new HelpEntry("open-shared-collection", "OpenSharedCollection", "sharing-a-collection",
                    [
                        new HelpText("OpenSharedCollectionA1", Markup: true)
                    ], Needs: HelpAvailability.AccountAvailable),
                new HelpEntry("leave-collection", "LeaveCollection", "sharing-a-collection",
                    [
                        new HelpText("LeaveCollectionA1"),
                        new HelpText("LeaveCollectionA2")
                    ], Needs: HelpAvailability.AccountAvailable),
                new HelpEntry("who-sees-name", "WhoSeesName", "sharing-a-collection",
                    [
                        new HelpText("WhoSeesNameA1", Markup: true)
                    ], Needs: HelpAvailability.AccountAvailable, Related: ["share-collection", "collection-roles", "who-see-plants"]),
                new HelpEntry("who-see-plants", "WhoSeePlants", "sharing-a-collection",
                    [
                        new HelpFilled("WhoSeePlantsA1", "WhoSeePlantsA1Variant", "WhoSeePlantsA1Variant2", Markup: true)
                    ], Related: ["who-sees-name", "can-i-show-my-whole-collection", "share-collection"]),
                new HelpEntry("swap", "MarkSwap", "swaps-and-promises", [new HelpText("MarkSwapA1", Markup: true)], Related: ["swap-list", "promises"], Opens: [new HelpOpen("swap", "OpenSwap")]),
                new HelpEntry("swap-list", "AvailableForSwapPage", "swaps-and-promises", [new HelpText("AvailableForSwapPageA1")], Related: ["swap"]),
                new HelpEntry("promises", "ReserveCuttingFor", "swaps-and-promises",
                    [
                        new HelpText("ReserveCuttingForA1", Markup: true),
                        new HelpText("ReserveCuttingForA2", Markup: true),
                        new HelpText("ReserveCuttingForA3", Markup: true)
                    ], Related: ["swap"]),
                new HelpEntry("share-plant-or-cutting", "SharePlantOrCutting", "sharing-a-plant",
                    [
                        new HelpText("SharePlantOrCuttingA1", Markup: true),
                        new HelpText("SharePlantOrCuttingA2", Markup: true),
                        new HelpText("SharePlantOrCuttingA3", Markup: true),
                        new HelpText("SharePlantOrCuttingA4", Markup: true),
                        new HelpText("SharePlantOrCuttingA5", Markup: true),
                        new HelpText("SharePlantOrCuttingA6", Markup: true),
                        new HelpText("SharePlantOrCuttingA7", Markup: true)
                    ], Related: ["share-link-plants-page"]),
                new HelpEntry("share-link-plants-page", "ShareLinkPlantSPage", "sharing-a-plant",
                    [
                        new HelpText("ShareLinkPlantSPageA1", Markup: true),
                        new HelpText("ShareLinkPlantSPageA2", Markup: true),
                        new HelpText("ShareLinkPlantSPageA3", Markup: true),
                        new HelpText("ShareLinkPlantSPageA4")
                    ], Related: ["share-plant-or-cutting"]),
                new HelpEntry("compare", "CompareWithFriend", "sharing-a-plant", [new HelpText("CompareWithFriendA1")]),
                new HelpEntry("share-list", "SharePlantList", "sharing-a-plant", [new HelpText("SharePlantListA1")]),
                new HelpEntry("can-i-show-my-whole-collection", "CanIShowMyWholeCollection", "your-public-page",
                    [
                        new HelpText("CanIShowMyWholeCollectionA1"),
                        new HelpText("CanIShowMyWholeCollectionA2"),
                        new HelpText("CanIShowMyWholeCollectionA3"),
                        new HelpText("CanIShowMyWholeCollectionA4"),
                        new HelpText("CanIShowMyWholeCollectionA5")
                    ], Related: ["who-see-plants", "keep-plant-off-my-public-page", "public-page-for-part"], Opens: [new HelpOpen("settings/public-page", "OpenPublicPage")]),
                new HelpEntry("keep-plant-off-my-public-page", "KeepPlantOffMyPublicPage", "your-public-page",
                    [
                        new HelpText("KeepPlantOffMyPublicPageA1"),
                        new HelpText("KeepPlantOffMyPublicPageA2")
                    ], Related: ["can-i-show-my-whole-collection"]),
                new HelpEntry("public-page-for-part", "PublicPageForPart", "your-public-page",
                    [
                        new HelpText("PublicPageForPartA1"),
                        new HelpText("PublicPageForPartA2"),
                        new HelpText("PublicPageForPartA3")
                    ], Related: ["can-i-show-my-whole-collection"]),
                new HelpEntry("someone-sent-me-link-their", "SomeoneSentMeLinkTheir", "your-public-page", [new HelpText("SomeoneSentMeLinkTheirA1", Markup: true)]),
            ]),
    ];

    /// <summary>Every question, in the order the topics and their headings have them.</summary>
    public static IReadOnlyList<HelpEntry> AllEntries { get; } = Topics.SelectMany(t => t.Entries).ToList();

    /// <summary>The topic with this id, or null.</summary>
    public static HelpTopic? FindTopic(string? id) =>
        string.IsNullOrWhiteSpace(id) ? null : Topics.FirstOrDefault(t => t.Id == id);

    /// <summary>The entry with this id, or the one it used to have, or null.</summary>
    public static HelpEntry? FindEntry(string? id) =>
        string.IsNullOrWhiteSpace(id)
            ? null
            : AllEntries.FirstOrDefault(e => e.Id == id || e.LegacyIds?.Contains(id) == true);

    /// <summary>The topic an entry stands in, or null.</summary>
    public static HelpTopic? TopicOf(string? entryId) =>
        string.IsNullOrWhiteSpace(entryId) ? null : Topics.FirstOrDefault(t => t.Entries.Any(e => e.Id == entryId));

    /// <summary>The heading an entry stands under, or null.</summary>
    public static HelpGroup? GroupOf(string? entryId)
    {
        if (TopicOf(entryId) is not { } topic || topic.Entries.FirstOrDefault(e => e.Id == entryId) is not { } entry)
            return null;
        return topic.Groups.FirstOrDefault(g => g.Id == entry.Group);
    }

    /// <summary>
    /// What a fragment of an address points at, or null when it names nothing here. It takes "help#back-up",
    /// "#back-up" or "back-up", and a topic id points at the topic, as the chips at the top do.
    /// </summary>
    public static HelpTarget? Resolve(string? fragment)
    {
        var id = Name(fragment);
        if (id.Length == 0)
            return null;
        if (FindTopic(id) is { } topic)
            return new(topic, null);
        if (FindEntry(id) is { } entry)
            return new(TopicOf(entry.Id)!, entry);
        return null;
    }

    // What comes before the last # is the page and its query, and what follows it is the name
    private static string Name(string? fragment)
    {
        var text = fragment?.Trim() ?? "";
        var hash = text.LastIndexOf('#');
        if (hash >= 0)
            return text[(hash + 1)..].Trim();
        var query = text.IndexOf('?');
        return (query >= 0 ? text[..query] : text).Trim();
    }
}

using System.Text.RegularExpressions;

using Stikling.Core.Models;

namespace Stikling.Core.Rooms;

// What a spot is likely to be, from its name in English or Danish
public static partial class RoomMap
{
    /// <summary>
    /// What a spot with this name is likely to be, or null when the name doesn't say. Only for drawing a
    /// spot that hasn't been arranged, so a wrong guess is put right by arranging it.
    /// </summary>
    public static SpotKind? GuessKind(string name)
    {
        if (string.IsNullOrWhiteSpace(name))
            return null;

        // "Shelf on the wall" says what it is in two parts
        if (OnTheWall().IsMatch(name))
            return SpotKind.WallShelf;
        // People sleep in beds too, so on its own the word only counts when it's the whole name
        if (OnlyBed().IsMatch(name))
            return SpotKind.RaisedBed;

        // The thing itself comes first and what it's near after: "Floor by the window", "Bordet ved reolen"
        return Nearby().Split(name).Select(GuessPart).FirstOrDefault(kind => kind is not null);
    }

    // The order matters when a name has two of the words, with the more telling one first
    private static SpotKind? GuessPart(string part) =>
        WallShelfName().IsMatch(part) ? SpotKind.WallShelf
        : HangingName().IsMatch(part) ? SpotKind.Hanging
        : WindowsillName().IsMatch(part) ? SpotKind.Windowsill
        : RaisedBedName().IsMatch(part) ? SpotKind.RaisedBed
        : StandingShelfName().IsMatch(part) ? SpotKind.StandingShelf
        : TableName().IsMatch(part) ? SpotKind.Table
        : FloorName().IsMatch(part) ? SpotKind.Floor
        : WindowName().IsMatch(part) ? SpotKind.Windowsill
        : null;

    // English words have to stand on their own, so a tablet isn't a table and a track isn't a rack. Danish
    // ones are often the end of a longer word, like skrivebordet and vindueskarmen.
    private const RegexOptions Words = RegexOptions.IgnoreCase | RegexOptions.CultureInvariant;

    [GeneratedRegex(@"\b(by|near|next|beside|behind|under|below|above|over|on|in|at|from|to|of|with|ved|bag|foran|ovenpå|oven|på|i|fra|til|af|med|nær|mod|mellem)\b|[,/(–]", Words | RegexOptions.ExplicitCapture)]
    private static partial Regex Nearby();

    [GeneratedRegex(@"\b(shelf|shelves)\s+on\s+(the\s+)?wall\b|hylde\w*\s+på\s+væg", Words)]
    private static partial Regex OnTheWall();

    [GeneratedRegex(@"^\W*(the\s+)?beds?(\s*(no\.?|nr\.?|#)?\s*([0-9]+|[a-z]))?\W*$", Words)]
    private static partial Regex OnlyBed();

    [GeneratedRegex(@"\b(wall|floating|hanging)[\s-]*(mounted[\s-]*)?(shelf|shelves)\b|(væg|svæve|hænge)(hylde|reol)|\bsvævende\s+hylde", Words)]
    private static partial Regex WallShelfName();

    // Not hængekøje (hammock), hængsel (hinge), hængelås (padlock) or hængeskab (wall cabinet), nor a krog that is a nook, like læsekrog
    [GeneratedRegex(@"\b(hanging|hangs|hangers?|hooks?|macram[eé]|makram[eé])\b|\b(op)?hæng(?!ekøj|sel|elås|eskab)|(?<!tr)ampel(en)?\b|\bamp(len|ler|lerne)\b|\b(loft|lofts|væg|hænge)?krog(en|e|ene)?\b", Words)]
    private static partial Regex HangingName();

    [GeneratedRegex(@"\bwindow[\s-]*sills?\b|\bsills?\b|(?<!dør)karm(en|e|ene)?\b", Words)]
    private static partial Regex WindowsillName();

    [GeneratedRegex(@"\braised\s+(\w+\s+)?beds?\b|\b(garden|flower|vegetable|veg|herb)[\s-]*beds?\b|\b(window|balcony|planter)[\s-]*box(es)?\b|(høj|blomster|køkken|staude)bed(et|e|ene)?\b|\bbedet\b|(plante|altan|blomster)kasse(n|r|rne)?\b", Words)]
    private static partial Regex RaisedBedName();

    // Not the skab of venskab, selskab, landskab and fællesskab, nor a køleskab (fridge)
    [GeneratedRegex(@"\b(shelf|shelves|shelving|racks?|book-?(case|cases|shelf|shelves)|cabinets?|cupboards?)\b|reol(en|er|erne)?\b|hylde(n|r|rne)?\b|(?<!ven|sel|land|fælles|egen|køle)skab(et|e|ene)?\b|vitrine(n|r|rne)?\b", Words)]
    private static partial Regex StandingShelfName();

    [GeneratedRegex(@"\b(tables?|desks?|sideboards?|dressers?|bench|benches)\b|(?<!om)bord(et|e|ene)?\b|kommode(n|r|rne)?\b|bænk(en|e|ene)?\b|\bskænk(en)?\b", Words)]
    private static partial Regex TableName();

    // Not a storey, nor a floor lamp
    [GeneratedRegex(@"(?<!\b(ground|first|second|third|top|upper|lower|1st|2nd|3rd)\s+)\bfloor\b(?!\s*lamp)|gulv(et|e|ene)?\b", Words)]
    private static partial Regex FloorName();

    [GeneratedRegex(@"\bwindows?\b|vindue", Words)]
    private static partial Regex WindowName();
}

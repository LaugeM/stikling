using System.Globalization;
using Stikling.Core.Fields;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Import;

/// <summary>A watering, feeding or repotting from a column, to log on the day it was done.</summary>
public sealed record ImportCare(CareKind Kind, DateOnly On);

/// <summary>
/// One row of the spreadsheet as the plant it would become.
/// </summary>
/// <param name="Line">The row in the file, counting the heading row as 1.</param>
/// <param name="Draft">The plant to add. Its room is not set, see <paramref name="Place"/>.</param>
/// <param name="Place">The room, or "Room / Spot", as written in the file. Made when the plant is added.</param>
/// <param name="Problems">What in the row couldn't be read. That text is kept in About it.</param>
/// <param name="LooksLikeYours">A plant with the same name and date is already in the collection.</param>
/// <param name="CantAdd">Why the row can't be added, or null.</param>
public sealed record ImportRow(
    int Line,
    Plant Draft,
    string? Place,
    IReadOnlyList<ImportCare> Care,
    IReadOnlyList<string> Problems,
    bool LooksLikeYours,
    string? CantAdd)
{
    /// <summary>Ticked in the preview until the person unticks it.</summary>
    public bool TickedByDefault => CantAdd is null && !LooksLikeYours;
}

/// <summary>Turns the rows of a spreadsheet into plants to check before they are added.</summary>
public static class SpreadsheetImport
{
    /// <summary>
    /// One <see cref="ImportRow"/> per row of the sheet. <paramref name="matches"/> says what each
    /// column is. A column set to more than one field only counts the first time, and anything that
    /// has no field of its own, or can't be read, goes into About it so nothing in the file is lost.
    /// </summary>
    public static IReadOnlyList<ImportRow> Preview(
        Sheet sheet,
        IReadOnlyList<ImportField> matches,
        DateOrder order,
        PlantDictionary dictionary,
        IReadOnlyList<Plant> existing,
        DateOnly today,
        IReadOnlyList<ImportOwnField?>? targets = null)
    {
        var fields = new Dictionary<ImportField, int>();
        var aboutLines = new List<int>();
        var ownColumns = new List<(int Column, ImportOwnField Target)>();
        for (var column = 0; column < sheet.Headings.Count; column++)
        {
            var field = column < matches.Count ? matches[column] : ImportField.AboutLine;
            if (field == ImportField.Skip)
                continue;
            if (field == ImportField.OwnField)
            {
                // Without a target, or into a field another column fills, it is kept in About it
                var target = targets is not null && column < targets.Count ? targets[column] : null;
                if (target is null || ownColumns.Any(o => o.Target.PreviewId == target.PreviewId))
                    aboutLines.Add(column);
                else
                    ownColumns.Add((column, target));
                continue;
            }
            if (field == ImportField.AboutLine || !fields.TryAdd(field, column))
                aboutLines.Add(column);
        }

        var rows = new List<ImportRow>();
        for (var index = 0; index < sheet.Rows.Count; index++)
        {
            var cells = sheet.Rows[index];
            string? Get(ImportField field) =>
                fields.TryGetValue(field, out var column) && column < cells.Count && cells[column].Trim() is { Length: > 0 } text
                    ? text
                    : null;

            var problems = new List<string>();
            var unread = new List<(int Column, string Text)>();
            void CantRead(ImportField field, string problem)
            {
                problems.Add(problem);
                unread.Add((fields[field], Get(field)!));
            }

            var draft = new Plant();
            var leftover = (string?)null;
            var nameUnused = false;

            // Set first, since a name typed whole is compared with the name the plant would show
            if (Get(ImportField.NameSure) is { } sure)
            {
                if (PlantNames.ParseQualifier(sure) is { } qualifier)
                    draft.NameQualifier = qualifier;
                else
                    CantRead(ImportField.NameSure, F(Strings.Account.ProblemNameSure, sure));
            }
            draft.NameNote = PlantNames.Note(Get(ImportField.NameNote));

            var nickname = Get(ImportField.Nickname);
            var name = Get(ImportField.Name);
            if (Get(ImportField.Genus) is { } genus)
            {
                draft.Genus = genus;
                draft.Species = Get(ImportField.Species);
                draft.Cultivar = PlantNames.Cultivar(Get(ImportField.Cultivar));
                draft.Nickname = nickname;
                var other = name is not null
                    && !string.Equals(name, draft.BotanicalName, StringComparison.CurrentCultureIgnoreCase);
                if (nickname is null && other)
                    draft.Nickname = name;
                nameUnused = nickname is not null && other;
            }
            else
            {
                var read = name is null ? new Plant() : QuickAdd.ReadName(name, dictionary);
                draft.Genus = read.Genus;
                draft.Species = Get(ImportField.Species) ?? read.Species;
                draft.Cultivar = PlantNames.Cultivar(Get(ImportField.Cultivar)) ?? read.Cultivar;
                draft.Nickname = nickname ?? read.Nickname;
                leftover = read.Notes;
                nameUnused = nickname is not null && read.Nickname is not null;
            }

            // A name the Nickname column took the place of is kept in About it rather than lost
            if (nameUnused && !string.Equals(name, nickname, StringComparison.CurrentCultureIgnoreCase))
                unread.Add((fields[ImportField.Name], name!));

            if (Get(ImportField.Number) is { } number)
            {
                if (CollectionNumbers.Normalize(number) is { } code && CollectionNumbers.IsValid(code))
                    draft.CollectionNumber = code;
                else
                    CantRead(ImportField.Number, F(Strings.Account.ProblemNumber, number));
            }

            draft.Source = Get(ImportField.Source);
            draft.Tags = Get(ImportField.Tags) is { } tags ? ImportValues.ReadTags(tags) : [];

            if (Get(ImportField.GotOn) is { } gotOn)
            {
                var date = ImportValues.ReadDate(gotOn, order, today);
                if (date is null)
                    CantRead(ImportField.GotOn, F(Strings.Account.ProblemDate, gotOn));
                else if (date.Start > today)
                    CantRead(ImportField.GotOn, F(Strings.Account.ProblemFuture, gotOn));
                else
                    draft.AcquiredOn = date;
            }

            if (Get(ImportField.Origin) is { } origin)
            {
                if (ImportValues.ReadOrigin(origin) is { } value)
                    draft.Origin = value;
                else
                    CantRead(ImportField.Origin, F(Strings.Account.ProblemOrigin, origin));
            }

            if (Get(ImportField.Raised) is { } raised)
            {
                if (ImportValues.ReadRaised(raised) is { } value)
                    draft.RaisedAs = value;
                else
                    CantRead(ImportField.Raised, F(Strings.Account.ProblemRaised, raised));
            }

            if (Get(ImportField.Medium) is { } medium)
            {
                if (ImportValues.ReadMedium(medium) is { } value)
                    draft.Medium = value;
                else
                    CantRead(ImportField.Medium, F(Strings.Account.ProblemMedium, medium));
            }

            if (Get(ImportField.Status) is { } status)
            {
                // Only the status: the day it changed is unknown, and the model reads that as null
                if (ImportValues.ReadStatus(status) is { } value)
                    draft.Status = value;
                else
                    CantRead(ImportField.Status, F(Strings.Account.ProblemStatus, status));
            }

            if (Get(ImportField.Price) is { } price)
            {
                if (ImportValues.ReadPrice(price) is { } value)
                    draft.PricePaid = value;
                else
                    CantRead(ImportField.Price, F(Strings.Account.ProblemPrice, price));
            }

            if (Get(ImportField.HowMany) is { } howMany)
            {
                if (int.TryParse(howMany.Trim(), System.Globalization.NumberStyles.None, System.Globalization.CultureInfo.InvariantCulture, out var howManyValue) && howManyValue >= 1)
                    draft.Count = howManyValue == 1 ? null : howManyValue;
                else
                    CantRead(ImportField.HowMany, F(Strings.Account.ProblemHowMany, howMany));
            }

            var care = new List<ImportCare>();
            foreach (var (field, kind) in CareColumns)
            {
                if (Get(field) is not { } text)
                    continue;
                var date = ImportValues.ReadDate(text, order, today);
                if (date is null)
                    CantRead(field, F(Strings.Account.ProblemDate, text));
                else if (date.Start > today)
                    CantRead(field, F(Strings.Account.ProblemFuture, text));
                else if (date.Precision != DatePrecision.Day)
                    CantRead(field, F(Strings.Account.ProblemWholeDay, text));
                else
                    care.Add(new ImportCare(kind, date.Start));
            }

            foreach (var (column, target) in ownColumns)
            {
                if (column >= cells.Count || cells[column].Trim() is not { Length: > 0 } cell)
                    continue;
                var stored = ReadOwnValue(target, cell, order, today, out var problem);
                if (stored is { Length: > 0 })
                {
                    draft.OwnFields[target.PreviewId] = stored;
                    continue;
                }
                // Nothing to store and nothing wrong: the field is left empty rather than holding ""
                if (problem is null)
                    continue;
                problems.Add(problem);
                unread.Add((column, cell));
            }

            var notes = new List<string>();
            if (Get(ImportField.AboutIt) is { } about)
                notes.Add(about);
            if (leftover is not null)
                notes.Add(leftover);
            // Not linked, since the plant it names may not be imported: kept as text
            if (Get(ImportField.PottedWith) is { } pottedWith)
                notes.Add($"Potted with {pottedWith}");
            foreach (var column in aboutLines)
                if (column < cells.Count && cells[column].Trim() is { Length: > 0 } text)
                    notes.Add($"{sheet.Headings[column]}: {text}");
            notes.AddRange(unread.OrderBy(u => u.Column).Select(u => $"{sheet.Headings[u.Column]}: {u.Text}"));
            draft.Notes = notes.Count == 0 ? null : string.Join('\n', notes);

            var cantAdd = string.IsNullOrWhiteSpace(draft.Nickname) && string.IsNullOrWhiteSpace(draft.Genus) && draft.NameQualifier != NameQualifier.Unknown
                ? Strings.Account.CantAddNoName
                : draft.Validate(today).FirstOrDefault();
            var looksLikeYours = PlantMatches.SameNameEver(draft, existing).Any(p => p.AcquiredOn == draft.AcquiredOn);

            rows.Add(new ImportRow(
                sheet.RowNumber(index),
                draft,
                RoomName.Clean(Get(ImportField.Place)),
                care,
                problems,
                looksLikeYours,
                cantAdd));
        }
        return rows;
    }

    // The text a plant stores for a cell, or null with the problem to show when it can't be read as the field's kind.
    // Null without a problem when there is nothing to store, like a cell of only commas for a field of several picks.
    private static string? ReadOwnValue(ImportOwnField target, string cell, DateOrder order, DateOnly today, out string? problem)
    {
        problem = null;
        switch (target.Kind)
        {
            case OwnFieldKind.Number:
                var number = OwnFieldValues.Normalize(OwnFieldKind.Number, cell, out var error);
                if (error is null && number is not null)
                    return number;
                // "150 kr" reads too
                if (ImportValues.ReadPrice(cell) is { } price)
                    return price.ToString("0.####", CultureInfo.InvariantCulture);
                problem = F(Strings.Account.ProblemOwnNumber, cell, target.Name);
                return null;
            case OwnFieldKind.Date:
                if (ImportValues.ReadDate(cell, order, today) is not { } date)
                {
                    problem = F(Strings.Account.ProblemOwnDate, cell, target.Name);
                    return null;
                }
                if (date.Precision != DatePrecision.Day)
                {
                    problem = F(Strings.Account.ProblemOwnWholeDay, cell, target.Name);
                    return null;
                }
                return date.Start.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
            case OwnFieldKind.Choice when target.TakesSeveral:
                var picks = SplitPicks(target, cell);
                var joined = OwnFieldValues.JoinPicks(picks, target.Choices ?? []);
                if (joined is { Length: > OwnFieldValues.MaxTextLength })
                {
                    problem = F(Strings.Account.ProblemOwnTooLong, joined.Replace('\n', ','), target.Name);
                    return null;
                }
                return joined;
            default:
                if (target.HoldsLink)
                {
                    if (OwnFieldValues.TidyLink(cell) is not { } link)
                        return null;
                    cell = link;
                }
                if (cell.Length > OwnFieldValues.MaxTextLength)
                {
                    problem = F(Strings.Account.ProblemOwnTooLong, cell, target.Name);
                    return null;
                }
                return cell;
        }
    }

    // The picks in a cell: one per line, or when there is no line break and the cell as a whole isn't
    // a choice, one on each side of a comma or semicolon
    private static List<string> SplitPicks(ImportOwnField target, string cell)
    {
        if (cell.Contains((char)10) || cell.Contains((char)13))
            return OwnFieldValues.Picks(cell.Replace((char)13, (char)10));
        var whole = cell.Trim();
        if (target.Choices?.Any(c => string.Equals(c.Trim(), whole, StringComparison.CurrentCultureIgnoreCase)) == true)
            return OwnFieldValues.Picks(whole);
        return [.. whole.Split(',', ';').Select(p => p.Trim()).Where(p => p.Length > 0)];
    }

    private static readonly (ImportField Field, CareKind Kind)[] CareColumns =
    [
        (ImportField.LastWatered, CareKind.Watered),
        (ImportField.LastFed, CareKind.Fertilised),
        (ImportField.LastRepotted, CareKind.Repotted)
    ];
}

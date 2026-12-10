namespace Stikling.Core.Lights;

/// <summary>A few cities to pick a latitude from, so nobody has to look one up. City names are the same in every language.</summary>
public static class Cities
{
    public static readonly IReadOnlyList<(string Name, double Latitude)> All =
    [
        ("Aalborg", 57.05),
        ("Aarhus", 56.16),
        ("Amsterdam", 52.37),
        ("Auckland", -36.85),
        ("Bergen", 60.39),
        ("Berlin", 52.52),
        ("Buenos Aires", -34.60),
        ("Cape Town", -33.92),
        ("Copenhagen", 55.68),
        ("Dublin", 53.35),
        ("Edinburgh", 55.95),
        ("Esbjerg", 55.48),
        ("Gothenburg", 57.71),
        ("Hamburg", 53.55),
        ("Helsinki", 60.17),
        ("London", 51.51),
        ("Madrid", 40.42),
        ("Malmö", 55.60),
        ("Melbourne", -37.81),
        ("New York", 40.71),
        ("Nuuk", 64.18),
        ("Odense", 55.40),
        ("Oslo", 59.91),
        ("Paris", 48.86),
        ("Reykjavík", 64.15),
        ("Rome", 41.90),
        ("Singapore", 1.35),
        ("Stockholm", 59.33),
        ("Sydney", -33.87),
        ("Toronto", 43.65),
        ("Tórshavn", 62.01),
        ("Tromsø", 69.65),
        ("Vienna", 48.21),
        ("Warsaw", 52.23),
    ];
}

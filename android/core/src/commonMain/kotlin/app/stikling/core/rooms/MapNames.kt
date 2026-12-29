package app.stikling.core.rooms

/** Words from RoomMap.Names.cs, evaluated only for an unarranged place. */
internal object MapNames {
    // The web uses .NET Unicode word characters. \b and \w are ASCII-based in some
    // JVM/JS runtimes; platform-only inline flags are not portable to Android and JS.
    private const val word = """\p{L}\p{Mn}\p{Nd}\p{Pc}"""
    private const val edge = """(?:(?<![$word])(?=[$word])|(?<=[$word])(?![$word]))"""
    // .NET \s is TAB through CR, NEL and every Unicode separator. Neither JVM's default
    // ASCII \s nor JavaScript's \s (which includes BOM) is an exact substitute.
    private const val space = """\u0009-\u000D\u0085\p{Z}"""
    private fun words(pattern: String) = Regex(
        pattern.replace("""[\s-]""", "[$space-]").replace("""\s""", "[$space]")
            .replace("""\b""", edge).replace("""\w""", "[$word]").replace("""\W""", "[^$word]"),
        RegexOption.IGNORE_CASE,
    )

    private val Nearby = words("""\b(by|near|next|beside|behind|under|below|above|over|on|in|at|from|to|of|with|ved|bag|foran|ovenpå|oven|på|i|fra|til|af|med|nær|mod|mellem)\b|[,/(–]""")
    private val OnTheWall = words("""\b(shelf|shelves)\s+on\s+(the\s+)?wall\b|hylde\w*\s+på\s+væg""")
    private val OnlyBed = words("""^\W*(the\s+)?beds?(\s*(no\.?|nr\.?|#)?\s*([0-9]+|[a-z]))?\W*$""")
    private val WallShelfName = words("""\b(wall|floating|hanging)[\s-]*(mounted[\s-]*)?(shelf|shelves)\b|(væg|svæve|hænge)(hylde|reol)|\bsvævende\s+hylde""")
    private val HangingName = words("""\b(hanging|hangs|hangers?|hooks?|macram[eé]|makram[eé])\b|\b(op)?hæng(?!ekøj|sel|elås|eskab)|(?<!tr)ampel(en)?\b|\bamp(len|ler|lerne)\b|\b(loft|lofts|væg|hænge)?krog(en|e|ene)?\b""")
    private val WindowsillName = words("""\bwindow[\s-]*sills?\b|\bsills?\b|(?<!dør)karm(en|e|ene)?\b""")
    private val RaisedBedName = words("""\braised\s+(\w+\s+)?beds?\b|\b(garden|flower|vegetable|veg|herb)[\s-]*beds?\b|\b(window|balcony|planter)[\s-]*box(es)?\b|(høj|blomster|køkken|staude)bed(et|e|ene)?\b|\bbedet\b|(plante|altan|blomster)kasse(n|r|rne)?\b""")
    private val StandingShelfName = words("""\b(shelf|shelves|shelving|racks?|book-?(case|cases|shelf|shelves)|cabinets?|cupboards?)\b|reol(en|er|erne)?\b|hylde(n|r|rne)?\b|(?<!ven|sel|land|fælles|egen|køle)skab(et|e|ene)?\b|vitrine(n|r|rne)?\b""")
    private val TableName = words("""\b(tables?|desks?|sideboards?|dressers?|bench|benches)\b|(?<!om)bord(et|e|ene)?\b|kommode(n|r|rne)?\b|bænk(en|e|ene)?\b|\bskænk(en)?\b""")
    private val FloorName = words("""\bfloor\b(?!\s*lamp)|gulv(et|e|ene)?\b""")
    private val WindowName = words("""\bwindows?\b|vindue""")
    private val floorWords = words("""\b(ground|first|second|third|top|upper|lower|1st|2nd|3rd)\s+floor\b""")

    fun guess(name:String):Furniture? {
        if(OnTheWall.containsMatchIn(name))return Furniture.WallShelf
        if(OnlyBed.matches(name))return Furniture.RaisedBed
        return Nearby.split(name).firstNotNullOfOrNull { part ->
            when {
                WallShelfName.containsMatchIn(part)->Furniture.WallShelf
                HangingName.containsMatchIn(part)->Furniture.Hanging
                WindowsillName.containsMatchIn(part)->Furniture.Windowsill
                RaisedBedName.containsMatchIn(part)->Furniture.RaisedBed
                StandingShelfName.containsMatchIn(part)->Furniture.StandingShelf
                TableName.containsMatchIn(part)->Furniture.Table
                FloorName.containsMatchIn(part.replace(floorWords,""))->Furniture.Floor
                WindowName.containsMatchIn(part)->Furniture.Windowsill
                else->null
            }
        }
    }
}

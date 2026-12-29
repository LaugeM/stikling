package app.stikling.core.rooms

/** Words from RoomMap.Names.cs, evaluated only for an unarranged place. */
internal object MapNames {
    private val Nearby = Regex("""\b(by|near|next|beside|behind|under|below|above|over|on|in|at|from|to|of|with|ved|bag|foran|ovenpå|oven|på|i|fra|til|af|med|nær|mod|mellem)\b|[,/(–]""", RegexOption.IGNORE_CASE)
    private val OnTheWall = Regex("""\b(shelf|shelves)\s+on\s+(the\s+)?wall\b|hylde\w*\s+på\s+væg""", RegexOption.IGNORE_CASE)
    private val OnlyBed = Regex("""^\W*(the\s+)?beds?(\s*(no\.?|nr\.?|#)?\s*([0-9]+|[a-z]))?\W*$""", RegexOption.IGNORE_CASE)
    private val WallShelfName = Regex("""\b(wall|floating|hanging)[\s-]*(mounted[\s-]*)?(shelf|shelves)\b|(væg|svæve|hænge)(hylde|reol)|\bsvævende\s+hylde""", RegexOption.IGNORE_CASE)
    private val HangingName = Regex("""\b(hanging|hangs|hangers?|hooks?|macram[eé]|makram[eé])\b|\b(op)?hæng(?!ekøj|sel|elås|eskab)|(?<!tr)ampel(en)?\b|\bamp(len|ler|lerne)\b|\b(loft|lofts|væg|hænge)?krog(en|e|ene)?\b""", RegexOption.IGNORE_CASE)
    private val WindowsillName = Regex("""\bwindow[\s-]*sills?\b|\bsills?\b|(?<!dør)karm(en|e|ene)?\b""", RegexOption.IGNORE_CASE)
    private val RaisedBedName = Regex("""\braised\s+(\w+\s+)?beds?\b|\b(garden|flower|vegetable|veg|herb)[\s-]*beds?\b|\b(window|balcony|planter)[\s-]*box(es)?\b|(høj|blomster|køkken|staude)bed(et|e|ene)?\b|\bbedet\b|(plante|altan|blomster)kasse(n|r|rne)?\b""", RegexOption.IGNORE_CASE)
    private val StandingShelfName = Regex("""\b(shelf|shelves|shelving|racks?|book-?(case|cases|shelf|shelves)|cabinets?|cupboards?)\b|reol(en|er|erne)?\b|hylde(n|r|rne)?\b|(?<!ven|sel|land|fælles|egen|køle)skab(et|e|ene)?\b|vitrine(n|r|rne)?\b""", RegexOption.IGNORE_CASE)
    private val TableName = Regex("""\b(tables?|desks?|sideboards?|dressers?|bench|benches)\b|(?<!om)bord(et|e|ene)?\b|kommode(n|r|rne)?\b|bænk(en|e|ene)?\b|\bskænk(en)?\b""", RegexOption.IGNORE_CASE)
    private val FloorName = Regex("""\bfloor\b(?!\s*lamp)|gulv(et|e|ene)?\b""", RegexOption.IGNORE_CASE)
    private val WindowName = Regex("""\bwindows?\b|vindue""", RegexOption.IGNORE_CASE)
    fun guess(name:String):Furniture? {
        if(OnTheWall.containsMatchIn(name))return Furniture.WallShelf
        if(OnlyBed.matches(name))return Furniture.RaisedBed
        val floorWords = Regex("""\b(ground|first|second|third|top|upper|lower|1st|2nd|3rd)\s+floor\b""", RegexOption.IGNORE_CASE)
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

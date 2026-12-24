package app.stikling.core.imports

/** Column names accepted by the two import pages, including their Danish spellings. */
enum class Column { AboutIt, AboutLine, Cultivar, Genus, GotOn, HowMany, LastFed, LastRepotted, LastWatered, Medium, Method, Name, NameNote, NameSure, Nickname, Number, Origin, OwnField, Parent, Place, PottedWith, Price, Raised, Skip, Source, Species, StartedOn, Status, Tags }

internal object ImportWords {
    val plants = buildMap {
        for (word in listOf("name", "plant", "plant name", "botanical name", "latin name", "scientific name", "navn", "plante", "plantenavn", "latinsk navn")) put(word, Column.Name)
        for (word in listOf("number", "collection number", "plant number", "no", "nr", "plant no", "nummer")) put(word, Column.Number)
        for (word in listOf("nickname", "own name", "kaldenavn")) put(word, Column.Nickname)
        for (word in listOf("genus", "slægt")) put(word, Column.Genus)
        for (word in listOf("species", "art")) put(word, Column.Species)
        for (word in listOf("cultivar", "variety", "variant", "sort", "kultivar")) put(word, Column.Cultivar)
        for (word in listOf("name sure", "cf aff", "cf", "aff", "cf aff sp", "qualifier", "identification", "id status", "name certainty")) put(word, Column.NameSure)
        for (word in listOf("locality or code", "locality", "collector code", "collector number", "collector no", "collection code", "field number", "field no", "voucher", "origin locality")) put(word, Column.NameNote)
        for (word in listOf("room", "location", "place", "spot", "where", "rum", "hvor", "værelse", "placering", "sted")) put(word, Column.Place)
        for (word in listOf("acquired", "date acquired", "got", "date got", "bought", "purchased", "purchase date", "købt", "købsdato", "anskaffet", "dato")) put(word, Column.GotOn)
        for (word in listOf("origin", "how got", "oprindelse")) put(word, Column.Origin)
        for (word in listOf("raised", "raised as", "how raised", "propagation type", "grown as", "tc", "opformering", "dyrket som")) put(word, Column.Raised)
        for (word in listOf("source", "from", "shop", "store", "bought from", "kilde", "fra", "butik", "forhandler")) put(word, Column.Source)
        for (word in listOf("price", "price paid", "cost", "pris", "købspris")) put(word, Column.Price)
        for (word in listOf("how many", "count", "qty", "quantity", "antal")) put(word, Column.HowMany)
        for (word in listOf("potted with")) put(word, Column.PottedWith)
        for (word in listOf("medium", "soil", "substrate", "grows in", "jord", "substrat")) put(word, Column.Medium)
        for (word in listOf("status")) put(word, Column.Status)
        for (word in listOf("tags", "tag", "labels", "mærker")) put(word, Column.Tags)
        for (word in listOf("notes", "note", "about", "about it", "comments", "comment", "noter", "bemærkninger", "kommentar", "kommentarer")) put(word, Column.AboutIt)
        for (word in listOf("watered", "last watered", "vandet", "sidst vandet")) put(word, Column.LastWatered)
        for (word in listOf("fed", "fertilised", "fertilized", "last fed", "gødet", "sidst gødet")) put(word, Column.LastFed)
        for (word in listOf("repotted", "last repotted", "omplantet", "sidst omplantet")) put(word, Column.LastRepotted)
    }
    val propagations = buildMap {
        for (word in listOf("name", "plant", "plant name", "cutting", "botanical name", "latin name", "scientific name", "navn", "plante", "plantenavn", "stikling", "latinsk navn")) put(word, Column.Name)
        for (word in listOf("nickname", "own name", "kaldenavn")) put(word, Column.Nickname)
        for (word in listOf("genus", "slægt")) put(word, Column.Genus)
        for (word in listOf("species", "art")) put(word, Column.Species)
        for (word in listOf("cultivar", "variety", "variant", "sort", "kultivar")) put(word, Column.Cultivar)
        for (word in listOf("name sure", "cf aff", "cf", "aff", "cf aff sp", "qualifier", "identification", "name certainty")) put(word, Column.NameSure)
        for (word in listOf("locality or code", "locality", "collector code", "collector number", "field number", "voucher")) put(word, Column.NameNote)
        for (word in listOf("parent", "parent plant", "mother", "mother plant", "taken from", "from plant", "cut from", "moder", "moderplante", "mor", "taget fra")) put(word, Column.Parent)
        for (word in listOf("room", "location", "place", "spot", "where", "rum", "hvor", "værelse", "placering", "sted")) put(word, Column.Place)
        for (word in listOf("started", "started on", "start date", "date started", "date", "sat", "startet", "startdato", "dato", "sat i vand")) put(word, Column.StartedOn)
        for (word in listOf("method", "type", "how", "propagation method", "metode", "fremgangsmåde")) put(word, Column.Method)
        for (word in listOf("medium", "rooting medium", "substrate", "in", "soil", "jord", "substrat", "vækstmedie")) put(word, Column.Medium)
        for (word in listOf("how many", "count", "qty", "quantity", "antal")) put(word, Column.HowMany)
        for (word in listOf("notes", "note", "about", "about it", "comments", "comment", "noter", "bemærkninger", "kommentar", "kommentarer")) put(word, Column.AboutIt)
    }
    val exports = listOf(
        true to listOf("Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Name sure", "Locality or code", "Status", "Room", "Acquired", "Origin", "Raised", "Source", "Price paid", "How many", "Potted with", "Tags", "Notes", "Added"),
        true to listOf("Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Name sure", "Locality or code", "Status", "Room", "Acquired", "Origin", "Raised", "Source", "Price paid", "How many", "Tags", "Notes", "Added"),
        true to listOf("Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Name sure", "Locality or code", "Status", "Room", "Acquired", "Origin", "Raised", "Source", "Price paid", "Tags", "Notes", "Added"),
        false to listOf("Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Name sure", "Locality or code", "Status", "Room", "Acquired", "Origin", "Source", "Price paid", "Tags", "Notes", "Added"),
        false to listOf("Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Status", "Room", "Acquired", "Origin", "Source", "Price paid", "Tags", "Notes", "Added"),
        false to listOf("Name", "Nickname", "Genus", "Species", "Cultivar", "Status", "Room", "Acquired", "Origin", "Source", "Price paid", "Tags", "Notes", "Added"),
    )
    val status = mapOf(
        "active" to "Active",
        "alive" to "Active",
        "bortgivet" to "GivenAway",
        "dead" to "Died",
        "died" to "Died",
        "død" to "Died",
        "døde" to "Died",
        "gaveaway" to "GivenAway",
        "givenaway" to "GivenAway",
        "givetvæk" to "GivenAway",
        "incollection" to "Active",
        "isamling" to "Active",
        "levende" to "Active",
        "sold" to "Sold",
        "solgt" to "Sold",
    )
    val origin = mapOf(
        "bought" to "Purchased",
        "bytte" to "Swap",
        "byttet" to "Swap",
        "cutting" to "Propagated",
        "formeret" to "Propagated",
        "frø" to "GrownFromSeed",
        "gave" to "Gift",
        "gift" to "Gift",
        "grownfromseed" to "GrownFromSeed",
        "købt" to "Purchased",
        "present" to "Gift",
        "propagated" to "Propagated",
        "purchased" to "Purchased",
        "seed" to "GrownFromSeed",
        "shop" to "Purchased",
        "stikling" to "Propagated",
        "swap" to "Swap",
        "trade" to "Swap",
        "traded" to "Swap",
        "ukendt" to "Unknown",
        "unknown" to "Unknown",
    )
    val raised = mapOf(
        "cutting" to "Cutting",
        "deling" to "Cutting",
        "division" to "Cutting",
        "fromacuttingordivision" to "Cutting",
        "fromseed" to "Seed",
        "frø" to "Seed",
        "nursery" to "NurseryGrown",
        "nurserygrown" to "NurseryGrown",
        "rootedcutting" to "Cutting",
        "seed" to "Seed",
        "seedgrown" to "Seed",
        "stikling" to "Cutting",
        "tc" to "TissueCulture",
        "tissue" to "TissueCulture",
        "tissueculture" to "TissueCulture",
        "vildtindsamlet" to "WildCollected",
        "vævskultur" to "TissueCulture",
        "wc" to "WildCollected",
        "wild" to "WildCollected",
        "wildcollected" to "WildCollected",
    )
    val medium = mapOf(
        "andet" to "Other",
        "bark" to "OrchidBark",
        "clayballs" to "Leca",
        "cormriser" to "CormRiser",
        "jord" to "Soil",
        "leca" to "Leca",
        "lecakugler" to "Leca",
        "mos" to "Sphagnum",
        "moss" to "Sphagnum",
        "muld" to "Soil",
        "orchidbark" to "OrchidBark",
        "other" to "Other",
        "perlite" to "Perlite",
        "pon" to "Pon",
        "pottingmix" to "Soil",
        "soil" to "Soil",
        "sphagnum" to "Sphagnum",
        "sphagnummoss" to "Sphagnum",
        "vand" to "Water",
        "water" to "Water",
    )
    val method = mapOf(
        "aflægger" to "AirLayer",
        "airlayer" to "AirLayer",
        "airlayering" to "AirLayer",
        "andet" to "Other",
        "blad" to "Leaf",
        "bladstikling" to "Leaf",
        "corm" to "Corm",
        "corms" to "Corm",
        "cutting" to "Cutting",
        "cuttings" to "Cutting",
        "deling" to "Division",
        "divided" to "Division",
        "division" to "Division",
        "frø" to "Seed",
        "kindel" to "Offset",
        "knold" to "Corm",
        "leaf" to "Leaf",
        "leafcutting" to "Leaf",
        "offset" to "Offset",
        "offshoot" to "Offset",
        "other" to "Other",
        "pup" to "Offset",
        "seed" to "Seed",
        "seeds" to "Seed",
        "sideskud" to "Offset",
        "sown" to "Seed",
        "stemcutting" to "Cutting",
        "stikling" to "Cutting",
    )
}

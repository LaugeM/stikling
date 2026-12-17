package app.stikling.core.today

// From Stikling.Core/Resources/Care, Plants and Propagations (.resx and .da.resx).
internal object TodayStrings {
    private val texts = mapOf(
        "TreatmentDue" to ("Treatment due" to "Tid til behandling"),
        "CheckForPests" to ("Check for pests" to "Tjek for skadedyr"),
        "LabelCare" to ("Care" to "Pleje"),
        "LabelCleanLeaves" to ("Clean the leaves" to "Rens bladene"),
        "LabelFertilise" to ("Fertilise" to "Gød"),
        "LabelFlush" to ("Flush" to "Skyl"),
        "LabelHarvest" to ("Harvest" to "Høst"),
        "LabelPrune" to ("Prune" to "Beskær"),
        "LabelRepot" to ("Repot" to "Ompot"),
        "LabelRotate" to ("Rotate" to "Drej"),
        "LabelWithFeed" to ("{0} with {1}" to "{0} med {1}"),
        "NoRoomName" to ("No room" to "Intet rum"),
        "NoticeAndMore" to ("and {0} more" to "og {0} til"),
        "NoticeBackToLookOver" to ("{0} to look over after your time away" to "{0} at se til nu du er tilbage"),
        "NoticeCareMany" to ("{0}: {1} plants" to "{0}: {1} planter"),
        "NoticeCareOne" to ("{0}: {1}" to "{0}: {1}"),
        "NoticeCheckMany" to ("Check {0} propagations" to "Tjek {0} stiklinger"),
        "NoticeCheckOne" to ("Check {0}" to "Tjek {0}"),
        "NoticeCheck_One" to ("{0} pest case to check" to "{0} sag at tjekke"),
        "NoticeCheck_Other" to ("{0} pest cases to check" to "{0} sager at tjekke"),
        "NoticeFlaggedMany" to ("{0} need attention" to "{0} skal ses på"),
        "NoticeFlaggedOne" to ("{0} needs attention" to "{0} skal ses på"),
        "NoticeGoRound" to ("Go round {0}" to "Gå en runde i {0}"),
        "NoticeLookAgainMany" to ("Look again at {0} plants" to "Se på {0} planter igen"),
        "NoticeLookAgainOne" to ("Look again at {0}" to "Se på {0} igen"),
        "NoticePhoto_One" to ("Take {0} photo" to "Tag {0} billede"),
        "NoticePhoto_Other" to ("Take {0} photos" to "Tag {0} billeder"),
        "NoticePlanDone_One" to ("{0} treatment plan done" to "{0} behandlingsplan færdig"),
        "NoticePlanDone_Other" to ("{0} treatment plans done" to "{0} behandlingsplaner færdige"),
        "NoticeQuarantineMany" to ("Quarantine is up for {0} plants" to "Karantænen er slut for {0} planter"),
        "NoticeQuarantineOne" to ("Quarantine is up for {0}" to "Karantænen er slut for {0}"),
        "NoticeReady_One" to ("{0} pest case ready to resolve" to "{0} sag klar til at løses"),
        "NoticeReady_Other" to ("{0} pest cases ready to resolve" to "{0} sager klar til at løses"),
        "NoticeRestMany" to ("Have {0} plants gone dormant?" to "Er {0} planter gået i hvile?"),
        "NoticeRestOne" to ("Has {0} gone dormant?" to "Er {0} gået i hvile?"),
        "NoticeSoilMany" to ("Check the soil of {0} plants" to "Tjek jorden i {0} planter"),
        "NoticeSoilOne" to ("Check the soil of {0}" to "Tjek jorden i {0}"),
        "NoticeTransitionMany" to ("Check {0} plants moving to semi-hydro" to "Tjek {0} planter på vej over i semi-hydro"),
        "NoticeTransitionOne" to ("Check {0} in semi-hydro" to "Tjek {0} i semi-hydro"),
        "NoticeTreatmentDue_One" to ("{0} pest treatment due" to "{0} behandling mod skadedyr venter"),
        "NoticeTreatmentDue_Other" to ("{0} pest treatments due" to "{0} behandlinger mod skadedyr venter"),
        "PassDueNow" to ("Due now" to "Skal tjekkes nu"),
        "NameNone" to ("Unnamed plant" to "Plante uden navn"),
        "Plants.NameUnknown" to ("Name unknown" to "Navn ukendt"),
        "ListOfAirLayer" to ("Air layer of {0}" to "Luftaflægger af {0}"),
        "ListOfCorm" to ("Corm of {0}" to "Knold af {0}"),
        "ListOfCutting" to ("Cutting of {0}" to "Stikling af {0}"),
        "ListOfDivision" to ("Division of {0}" to "Deling af {0}"),
        "ListOfLeaf" to ("Leaf cutting of {0}" to "Bladstikling af {0}"),
        "ListOfOffset" to ("Offset of {0}" to "Aflægger af {0}"),
        "ListOfOther" to ("Propagation of {0}" to "Ny plante af {0}"),
        "ListOfSeed" to ("Seeds of {0}" to "Frø af {0}"),
        "ListUnnamedAirLayer" to ("Unnamed air layer" to "Luftaflægger uden navn"),
        "ListUnnamedCorm" to ("Unnamed corm" to "Knold uden navn"),
        "ListUnnamedCutting" to ("Unnamed cutting" to "Stikling uden navn"),
        "ListUnnamedDivision" to ("Unnamed division" to "Deling uden navn"),
        "ListUnnamedLeaf" to ("Unnamed leaf cutting" to "Bladstikling uden navn"),
        "ListUnnamedOffset" to ("Unnamed offset" to "Aflægger uden navn"),
        "ListUnnamedOther" to ("Unnamed propagation" to "Ny plante uden navn"),
        "ListUnnamedSeed" to ("Unnamed seeds" to "Frø uden navn"),
        "Propagations.NameUnknown" to ("Name unknown" to "Navn ukendt"),
        "UnnamedPropagation" to ("Unnamed propagation" to "Stikling uden navn"),
    )

    private val placeholder = Regex("""\{([01])\}""")

    fun format(language: String, key: String, vararg args: Any): String {
        val pair = texts.getValue(key)
        val template = if (language.substringBefore('-').equals("da", true)) pair.second else pair.first
        return placeholder.replace(template) { args[it.groupValues[1].toInt()].toString() }
    }
}

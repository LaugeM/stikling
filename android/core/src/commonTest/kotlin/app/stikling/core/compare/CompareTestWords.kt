package app.stikling.core.compare

// Wording copied from the .NET Compare and Shared resources for the reference cases.
internal fun testWords(language:String):ComparePhrase {
    val en=mapOf(
        "CanSpareNoStage_One" to "Can spare {0} cutting",
        "CanSpareNoStage_Other" to "Can spare {0} cuttings",
        "CanSpare_One" to "Can spare {0} {1} cutting",
        "CanSpare_Other" to "Can spare {0} {1} cuttings",
        "DifferenceTheirs" to "Theirs: {0}",
        "DifferenceTheirsNone" to "Theirs: no cultivar",
        "DifferenceYours" to "Yours: {0}",
        "DifferenceYoursNone" to "Yours: no cultivar",
        "ForThemCount_One" to "{0} for them",
        "ForThemCount_Other" to "{0} for them",
        "ForYouCount_One" to "{0} for you",
        "ForYouCount_Other" to "{0} for you",
        "KeptInStikling" to "Kept in Stikling, stikling.app",
        "ReplyCouldIHave" to "Could I have one of these?",
        "ReplyHello" to "Hi! I compared our plant lists in Stikling.",
        "ReplyICouldOffer" to "I could offer:",
        "ReplyWouldYouSwap" to "Would you like to swap some plants?",
        "SwapMarkCuttings" to "Cuttings to spare",
        "SwapMarkUpForSwap" to "Up for swap",
        "SwapStageRooted" to "rooted",
        "SwapStageRooting" to "rooting",
        "SwapStageStarted" to "just started"
    )
    val da=mapOf(
        "CanSpareNoStage_One" to "Kan undvære {0} stikling",
        "CanSpareNoStage_Other" to "Kan undvære {0} stiklinger",
        "CanSpare_One" to "Kan undvære {0} stikling, {1}",
        "CanSpare_Other" to "Kan undvære {0} stiklinger, {1}",
        "DifferenceTheirs" to "Hos dem: {0}",
        "DifferenceTheirsNone" to "Hos dem: ingen kultivar",
        "DifferenceYours" to "Hos dig: {0}",
        "DifferenceYoursNone" to "Hos dig: ingen kultivar",
        "ForThemCount_One" to "{0} til dem",
        "ForThemCount_Other" to "{0} til dem",
        "ForYouCount_One" to "{0} til dig",
        "ForYouCount_Other" to "{0} til dig",
        "KeptInStikling" to "Samlet i Stikling, stikling.app",
        "ReplyCouldIHave" to "Må jeg få en af dem her?",
        "ReplyHello" to "Hej, jeg har sammenlignet vores plantelister i Stikling.",
        "ReplyICouldOffer" to "Jeg kan tilbyde:",
        "ReplyWouldYouSwap" to "Har du lyst til at bytte nogle planter?",
        "SwapMarkCuttings" to "Stiklinger til overs",
        "SwapMarkUpForSwap" to "Til bytte",
        "SwapStageRooted" to "har slået rødder",
        "SwapStageRooting" to "slår rødder",
        "SwapStageStarted" to "lige startet"
    )
    val words=if(language=="da") da else en
    return ComparePhrase { key, count, args ->
        val suffix=if(count==null) "" else if(count==1) "_One" else "_Other"
        var text=words.getValue(key+suffix)
        for((i,arg) in args.withIndex()) text=text.replace("{"+i+"}",arg)
        text
    }
}

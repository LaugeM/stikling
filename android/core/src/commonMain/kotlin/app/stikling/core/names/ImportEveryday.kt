package app.stikling.core.names

/** Offline, multi-language lookup for imports. Keep all namesakes; the parser refuses an ambiguous common name. */
fun importEveryday(files:List<EverydayNames>):Map<String,List<NameSuggestion>> =
    files.flatMap { file -> file.plants.flatMap { plant -> plant.names.map { called ->
        nameKey(called) to NameSuggestion(plant.genus,plant.species,plant.cultivar,everyday=called)
    } } }.groupBy({it.first},{it.second})

package app.stikling.core.backup

import app.stikling.core.model.*
import app.stikling.core.storage.webField
import app.stikling.core.sync.string
import kotlinx.serialization.json.JsonObject
import app.stikling.core.today.displayName

fun Subject.backupName(language: String): String = displayName(language)

private fun JsonObject.text(name: String) = webField(name).string

/** The name to show in lists: the nickname, else the botanical name. */
internal fun JsonObject.plantName(id: String, language: String): String = Plant(
    id = id,
    nickname = text("nickname"),
    genus = text("genus"),
    species = text("species"),
    cultivar = text("cultivar"),
    nameQualifier = text("nameQualifier")?.let { DotNetEnum.parse(it, NameQualifier.entries) },
    nameNote = text("nameNote"),
).displayName(language)

internal fun JsonObject.propagationName(id: String, language: String): String = Propagation(
    id = id,
    nickname = text("nickname"),
    genus = text("genus"),
    species = text("species"),
    cultivar = text("cultivar"),
    nameQualifier = text("nameQualifier")?.let { DotNetEnum.parse(it, NameQualifier.entries) },
    nameNote = text("nameNote"),
).displayName(language)

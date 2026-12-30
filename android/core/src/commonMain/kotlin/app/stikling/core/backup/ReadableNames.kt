package app.stikling.core.backup

import app.stikling.core.model.Subject
import app.stikling.core.today.displayName

fun Subject.backupName(language: String): String = displayName(language)

package app.stikling.share

import app.stikling.DisplayFormats
import app.stikling.displayFormats
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Date printed on each share-card photo, before the optional number of days since it started. */
internal fun cardPhotoFormatter(locale: Locale, selection: DisplayFormats = displayFormats): DateTimeFormatter =
    selection.fullDate(locale)

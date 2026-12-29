package app.stikling.labels

/** Which collection refresh and local reload produced the sheet being handed to Android. */
internal data class PrintRead(val revision: Long, val reload: Int)

internal fun PrintRead?.canHandOff(
    current: PrintRead,
    sameCollection: Boolean,
    stillChosen: Boolean,
): Boolean = sameCollection && stillChosen && this == current

package app.stikling.core.photos

/** A question is valid for exactly the selected photo identities it showed, not for a number of photos.
 * A gallery intent, camera or other window can change the inbox between the two taps. */
fun confirmedInboxDiscard(asked: Set<String>, selected: Set<String>): Set<String> =
    if (asked.isNotEmpty() && asked == selected) asked else emptySet()

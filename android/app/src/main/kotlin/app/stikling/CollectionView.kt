package app.stikling

import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace

internal data class CollectionView(val space: RecordSpace = MainSpaces.collection, val revision: Long = 0)

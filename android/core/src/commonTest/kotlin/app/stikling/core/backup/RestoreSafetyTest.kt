package app.stikling.core.backup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RestoreSafetyTest {
    @Test fun noLocalContentNeedsNoBackupOrSecondQuestion() = runTest {
        var merged = 0
        protectRestore({ false }, { error("unexpected backup") }, { error("unexpected question") }, { merged++ })
        assertEquals(1, merged)
    }

    @Test fun aVerifiedFullCopyPrecedesTheMerge() = runTest {
        val actions = mutableListOf<String>()
        protectRestore({ true }, { actions += "save"; true }, { error("unexpected question") }, { actions += "merge" })
        assertEquals(listOf("save","merge"), actions)
    }

    @Test fun anUnverifiedCopyCanBeRetriedWithoutMergingTwice() = runTest {
        val actions = mutableListOf<String>()
        var first = true
        protectRestore({ true }, { actions += "save"; (!first).also { first = false } },
            { actions += "retry"; true }, { actions += "merge" })
        assertEquals(listOf("save","retry","save","merge"), actions)
    }

    @Test fun onlyAnExplicitSkipPermitsMergeAfterFailedPublication() = runTest {
        val actions = mutableListOf<String>()
        protectRestore({ true }, { actions += "save"; false }, { actions += "skip"; false }, { actions += "merge" })
        assertEquals(listOf("save","skip","merge"), actions)
    }

    @Test fun unreadableLocalRecordsCanBeRetriedOrExplicitlySkipped() = runTest {
        var attempts = 0
        var decisions = 0
        var merges = 0
        protectRestore({ true }, { attempts++; error("unreadable local records") },
            { ++decisions == 1 }, { merges++ })
        assertEquals(2, attempts)
        assertEquals(2, decisions)
        assertEquals(1, merges)
    }

    @Test fun aFailureReadingTheIncomingBackupCannotBeSkipped() = runTest {
        var decisions = 0
        assertFailsWith<BackupFormatException> {
            protectRestore({ true }, { true }, { decisions++; false }, { throw BackupFormatException("input") })
        }
        assertEquals(0, decisions)
    }

    @Test fun cancellingEitherPickerOrWarningDoesNotRestore() = runTest {
        var merged = 0
        for (inPicker in listOf(true, false)) {
            assertFailsWith<CancellationException> {
                protectRestore({ true }, { if (inPicker) throw CancellationException(); false },
                    { throw CancellationException() }, { merged++ })
            }
        }
        assertEquals(0, merged)
    }
}

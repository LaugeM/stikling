package app.stikling.core.plants

import kotlin.test.Test
import kotlin.test.assertEquals

class TableSettingsTest {
    private val fid = "abcdef00-1234-4567-89ab-000000000002"

    @Test fun theColumnsMatchTheWeb() {
        assertEquals(
            listOf("Name", "Cultivar", "Watered", "Fed", "Genus", "Species", "EverydayName", "Room", "Got",
                "Origin", "Raised", "Source", "Price", "Medium", "LikesLight", "LikesWater", "LikesHumidity",
                "Season", "Repotted", "Moisture", "Status", "Tags", "Added", "Number", "Generation"),
            PlantColumn.entries.map { it.name }
        )
    }

    @Test fun nothingStoredGivesTheDefaults() {
        val defaults = TableSettings(listOf("Name", "Cultivar", "Watered", "Fed"), "Name")
        assertEquals(defaults, TableSettings())
        assertEquals(defaults, TableSettings.parse(null, null, emptySet()))
        assertEquals(defaults, TableSettings.parse("", "", emptySet()))
        assertEquals(defaults, TableSettings.parse(" , ,", " ", emptySet()))
    }

    @Test fun storedColumnsAndSortReadBackTheSame() {
        val fields = setOf(fid)
        val settings = TableSettings.parse("Name,Cultivar,field:$fid", "field:$fid desc", fields)
        assertEquals(TableSettings(listOf("Name", "Cultivar", "field:$fid"), "field:$fid desc"), settings)
        assertEquals(settings, TableSettings.parse(settings.columns.joinToString(","), settings.sort, fields))
    }

    @Test fun unknownColumnsAndFieldsAreDropped() {
        assertEquals(TableSettings(listOf("Name"), "Name"),
            TableSettings.parse("Name,Nope,field:abcdef00-1234-4567-89ab-000000000009", "Nope desc", setOf(fid)))
        assertEquals(TableSettings(listOf("Name"), "Name"),
            TableSettings.parse("Name,field:$fid", "field:$fid desc", emptySet()))
    }

    @Test fun aHiddenColumnCantStayTheSort() {
        assertEquals(TableSettings(listOf("Name", "Cultivar"), "Name"),
            TableSettings.parse("Name,Cultivar", "Watered desc", emptySet()))
        assertEquals("Name", TableSettings.parse(null, "field:$fid desc", setOf(fid)).sort)
    }

    @Test fun nameIsFirstAndNothingRepeats() {
        assertEquals(listOf("Name", "Watered", "Fed"),
            TableSettings.parse("Watered,Name,Fed,Watered", null, emptySet()).columns)
        assertEquals(listOf("Name", "Cultivar", "Watered"),
            TableSettings.parse("Cultivar,Watered", null, emptySet()).columns)
    }

    @Test fun theSortReadsDescendingOnlyAsWritten() {
        assertEquals("Watered desc", TableSettings.parse(null, "Watered desc", emptySet()).sort)
        assertEquals("Watered", TableSettings.parse(null, "Watered", emptySet()).sort)
        assertEquals("Name", TableSettings.parse(null, "Watered DESC", emptySet()).sort)
        assertEquals("Name", TableSettings.parse(null, "Watered desc extra", emptySet()).sort)
        assertEquals("field:$fid desc",
            TableSettings.parse("Name,field:$fid", "field:$fid desc", setOf(fid)).sort)
    }

    @Test fun aColumnMovesButNameStaysFirst() {
        val settings = TableSettings()
        assertEquals(listOf("Name", "Watered", "Fed", "Cultivar"), settings.move(1, 3).columns)
        assertEquals(listOf("Name", "Watered", "Cultivar", "Fed"), settings.move(2, 1).columns)
        assertEquals(listOf("Name", "Watered", "Cultivar", "Fed"), settings.move(2, 0).columns)
        assertEquals(listOf("Name", "Watered", "Cultivar", "Fed"), settings.move(2, -3).columns)
        assertEquals(settings, settings.move(0, 2))
        assertEquals(settings, settings.move(4, 1))
        assertEquals(settings, settings.move(2, 2))
        assertEquals("Fed desc", TableSettings(sort = "Fed desc").move(1, 3).sort)
    }

    @Test fun aColumnTogglesOnAndOffButNameStays() {
        val settings = TableSettings()
        assertEquals(listOf("Name", "Watered", "Fed"), settings.toggle("Cultivar").columns)
        assertEquals(listOf("Name", "Cultivar", "Watered", "Fed", "Genus"), settings.toggle("Genus").columns)
        assertEquals(listOf("Name", "Cultivar", "Watered", "Fed", "field:$fid"), settings.toggle("field:$fid").columns)
        assertEquals(settings, settings.toggle("Name"))
    }

    @Test fun hidingTheSortedColumnResetsTheSort() {
        val settings = TableSettings(listOf("Name", "Watered"), "Watered desc")
        assertEquals(TableSettings(listOf("Name"), "Name"), settings.toggle("Watered"))
        assertEquals(TableSettings(listOf("Name", "Watered", "Cultivar"), "Watered desc"), settings.toggle("Cultivar"))
    }

    @Test fun tappingAHeadingTurnsTheOrderRoundOrSortsByIt() {
        assertEquals("Name desc", TableSettings().tap("Name").sort)
        assertEquals("Name", TableSettings(sort = "Name desc").tap("Name").sort)
        assertEquals("Watered desc", TableSettings().tap("Watered").sort)
        assertEquals("Watered", TableSettings(sort = "Watered desc").tap("Watered").sort)
        assertEquals("Fed desc", TableSettings(sort = "Watered desc").tap("Fed").sort)
        assertEquals("Cultivar", TableSettings().tap("Cultivar").sort)
        assertEquals("Genus", TableSettings().tap("Genus").sort)
        assertEquals("Got desc", TableSettings().tap("Got").sort)
        assertEquals("Added desc", TableSettings().tap("Added").sort)
        assertEquals("Repotted desc", TableSettings().tap("Repotted").sort)
        assertEquals("field:$fid", TableSettings().tap("field:$fid").sort)
        assertEquals(TableSettings().columns, TableSettings().tap("Watered").columns)
    }
}

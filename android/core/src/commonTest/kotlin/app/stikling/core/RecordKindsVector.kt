package app.stikling.core

import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordOwner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal object RecordKindsVector {
    private val expected by lazy {
        Json.parseToJsonElement(goldenVectors("record-kinds")).jsonObject.getValue("cases")
            .jsonArray.single().jsonObject.getValue("expected").jsonObject
    }

    val kinds by lazy {
        expected.getValue("kinds").jsonArray.map { row ->
            val kind = row.jsonObject
            RecordKind(
                name = kind.getValue("name").jsonPrimitive.content,
                owner = RecordOwner.valueOf(kind.getValue("owner").jsonPrimitive.content),
                isContent = kind.getValue("isContent").jsonPrimitive.boolean,
            )
        }
    }

    val backupLists by lazy {
        expected.getValue("backupLists").jsonArray.map { row ->
            val list = row.jsonObject
            list.getValue("kind").jsonPrimitive.content to list.getValue("property").jsonPrimitive.content
        }
    }
}

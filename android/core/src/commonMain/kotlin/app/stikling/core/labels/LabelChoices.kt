package app.stikling.core.labels

import app.stikling.core.model.DotNetEnum
import app.stikling.core.sync.wireJson
import kotlinx.serialization.json.*

enum class LabelTab { App, Tape, Sheet }
enum class LabelPaper { A4, Letter }
enum class LabelLayout { Pots, Stakes, Stickers }
data class LabelParts(val number: Boolean = true, val name: Boolean = true, val botanical: Boolean = true,
                      val date: Boolean = false, val qr: Boolean = false)
data class AppLabelSize(val id: String, val widthMm: Int, val heightMm: Int) {
    // The trade size of a narrow roll starts with its short edge, even though its text runs along the long edge.
    val caption get() = id.replace("x"," × ")
}
enum class LabelHint { NoRoomOnTape, TooLow, NoQrOnTape, TooSmallForQr }
enum class LabelAction { SharePictures, SavePictures, Print }
data class LabelShape(val widthMm: Double, val heightMm: Double, val cut: String = "none") {
    val stake get() = heightMm >= 2.5 * widthMm
    val oneLine get() = !stake && heightMm <= 12
    val paddingMm get() = (minOf(widthMm, heightMm) * .08).coerceIn(.8, 2.0)
    val qrFits: Boolean get() {
        val side = (if (stake) widthMm else heightMm) - 2 * paddingMm
        return side >= 9 && (stake || widthMm - 2 * paddingMm - side - 2 * side / 29 >= 10)
    }
}

/** Local print preferences only. No setting belongs to a plant, a cutting or a synced collection. */
data class LabelChoices(
    val tab: LabelTab = LabelTab.App, val appSize: String = "12x40", val customWidthMm: Int = 40,
    val customLengthMm: Int = 30, val tapeMm: Int = 12, val tapeLengthMm: Int = 40,
    val paper: LabelPaper = LabelPaper.A4, val layout: LabelLayout = LabelLayout.Pots,
    val parts: LabelParts = LabelParts(),
) {
    fun normalized() = copy(
        appSize = appSize.takeIf { it == "custom" || appSizes.any { s -> s.id == it } } ?: "12x40",
        customWidthMm = customWidthMm.coerceIn(10,100), customLengthMm = customLengthMm.coerceIn(10,100),
        tapeMm = tapeMm.takeIf { it in tapeWidths } ?: 12, tapeLengthMm = tapeLengthMm.takeIf { it in tapeLengths } ?: 40,
    )

    fun shape(): LabelShape = with(normalized()) {
        when (tab) {
            LabelTab.Tape -> LabelShape(tapeLengthMm.toDouble(), tapeMm.toDouble())
            LabelTab.Sheet -> when (layout) {
                LabelLayout.Pots -> LabelShape(50.0,25.0,"box")
                LabelLayout.Stakes -> LabelShape(15.0,120.0,"point")
                LabelLayout.Stickers -> if (paper == LabelPaper.A4) LabelShape(63.5,38.1) else LabelShape(66.675,25.4)
            }
            LabelTab.App -> if (appSize == "custom") LabelShape(customWidthMm.toDouble(), customLengthMm.toDouble())
                else appSizes.first { it.id == appSize }.let { LabelShape(it.widthMm.toDouble(), it.heightMm.toDouble()) }
        }
    }

    /** Disabled tick boxes keep their saved choice when the person switches to a larger label. */
    fun visibleParts(): LabelParts = shape().let { parts.copy(botanical = parts.botanical && !it.oneLine,
        date = parts.date && !it.oneLine, qr = parts.qr && it.qrFits) }

    /** Reasons under the disabled boxes, in page order. Only the two tape messages take a width argument. */
    fun fitHints(): List<LabelHint> = buildList {
        val shape = shape()
        if (shape.oneLine) add(if (tab == LabelTab.Tape) LabelHint.NoRoomOnTape else LabelHint.TooLow)
        if (!shape.qrFits) add(if (tab == LabelTab.Tape) LabelHint.NoQrOnTape else LabelHint.TooSmallForQr)
    }

    /** Names the page action, without opening a printer or saving or sharing any picture. */
    fun action(canSharePictures: Boolean): LabelAction = when {
        tab != LabelTab.App -> LabelAction.Print
        canSharePictures -> LabelAction.SharePictures
        else -> LabelAction.SavePictures
    }

    val showsStickerStart get() = tab == LabelTab.Sheet && layout == LabelLayout.Stickers
    val stickersPerSheet get() = if (paper == LabelPaper.A4) 21 else 30
    fun stickerStart(value: Int) = value.coerceIn(1,stickersPerSheet)
    fun stickerCell(start: Int) = (stickerStart(start) - 1).let { it / 3 + 1 to it % 3 + 1 }
    fun sheetCount(start: Int, count: Int) = if (count < 1) 0 else
        ((stickerStart(start).toLong() - 1 + count + stickersPerSheet - 1) / stickersPerSheet).toInt()

    /** Returns the same device-only shape as LabelSettings.ToJson. The starting sticker is not saved. */
    fun toDeviceJson(): String = with(normalized()) {
        buildJsonObject {
            put("tab", tab.name); put("appSize", appSize); put("customWidthMm",customWidthMm)
            put("customLengthMm",customLengthMm); put("tapeMm",tapeMm); put("tapeLengthMm",tapeLengthMm)
            put("paper",paper.name); put("layout",layout.name)
            putJsonObject("parts") {
                put("number",parts.number); put("name",parts.name); put("botanical",parts.botanical)
                put("date",parts.date); put("qr",parts.qr)
            }
        }.toString()
    }

    companion object {
        const val deviceSetting = "labels-settings"
        val appSizes = listOf(AppLabelSize("12x40",40,12), AppLabelSize("14x30",30,14),
            AppLabelSize("40x30",40,30), AppLabelSize("50x30",50,30))
        val tapeWidths = listOf(9,12,18,24)
        val tapeLengths = listOf(30,40,50,60)

        /** Device settings use exact camel-case names, unlike collection rows. A malformed known value resets the whole settings object. */
        fun fromDeviceJson(raw: String?): LabelChoices {
            if (raw.isNullOrBlank()) return LabelChoices()
            return try {
                val obj = wireJson.parseToJsonElement(raw).jsonObject
                val parts = obj["parts"]?.takeUnless { it == JsonNull }?.jsonObject
                fun whole(name: String, fallback: Int) = obj[name]?.let { requireInt(it) } ?: fallback
                fun toggle(name: String, fallback: Boolean) = parts?.get(name)?.let {
                    val p = it.jsonPrimitive
                    require(!p.isString); requireNotNull(p.booleanOrNull)
                } ?: fallback
                val size = obj["appSize"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.let {
                    require(it.isString); it.content
                } ?: "12x40"
                LabelChoices(
                    readEnum(obj["tab"], LabelTab.entries, LabelTab.App),size,
                    whole("customWidthMm",40),whole("customLengthMm",30),whole("tapeMm",12),whole("tapeLengthMm",40),
                    readEnum(obj["paper"],LabelPaper.entries,LabelPaper.A4),readEnum(obj["layout"],LabelLayout.entries,LabelLayout.Pots),
                    LabelParts(toggle("number",true),toggle("name",true),toggle("botanical",true),toggle("date",false),toggle("qr",false))
                ).normalized()
            } catch (_: IllegalArgumentException) { LabelChoices() }
        }
        private fun requireInt(v: JsonElement): Int = v.jsonPrimitive.let {
            require(!it.isString); requireNotNull(it.intOrNull)
        }
        private fun <T: Enum<T>> readEnum(v: JsonElement?, options: List<T>, fallback: T): T {
            if (v == null) return fallback
            val p = v.jsonPrimitive
            if (!p.isString) return options.getOrNull(requireInt(v)) ?: fallback
            return DotNetEnum.parse(p.content, options, ignoreCase = true) ?: run {
                require(p.content.trim().toIntOrNull() != null) { "Unknown local label setting." }
                fallback
            }
        }
    }
}

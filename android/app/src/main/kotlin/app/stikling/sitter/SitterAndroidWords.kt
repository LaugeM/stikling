package app.stikling.sitter

import android.content.Context
import app.stikling.R
import app.stikling.core.care.SitterWords
import app.stikling.core.plantform.PlantFormUnits
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.datetime.LocalDate

internal class SitterAndroidWords(
    private val context: Context,
    private val locale: Locale,
    private val units: PlantFormUnits,
) : SitterWords {
    override val language = locale.toLanguageTag()
    override val inches = units.inches

    private fun res(resource: String): Int =
        when (resource) {
            "ci_plants" -> R.plurals.ci_plants
            "notify_every_day" -> R.string.notify_every_day
            "plant_actions_change" -> R.string.plant_actions_change
            "plant_form_feed_often" -> R.string.plant_form_feed_often
            "plant_form_method_bottom" -> R.string.plant_form_method_bottom
            "plant_form_method_hint_bottom" -> R.string.plant_form_method_hint_bottom
            "plant_form_method_hint_none" -> R.string.plant_form_method_hint_none
            "plant_form_method_hint_soak" -> R.string.plant_form_method_hint_soak
            "plant_form_method_hint_top" -> R.string.plant_form_method_hint_top
            "plant_form_method_soak" -> R.string.plant_form_method_soak
            "plant_form_method_top" -> R.string.plant_form_method_top
            "plant_form_months_range" -> R.string.plant_form_months_range
            "plant_form_photos" -> R.string.plant_form_photos
            "plant_form_tag_add" -> R.string.plant_form_tag_add
            "prop_list_loading" -> R.string.prop_list_loading
            "rooms_propagations" -> R.plurals.rooms_propagations
            "search_group_notes" -> R.string.search_group_notes
            "sitter_sheet_add_away" -> R.string.sitter_sheet_add_away
            "sitter_sheet_ask_help" -> R.string.sitter_sheet_ask_help
            "sitter_sheet_away" -> R.string.sitter_sheet_away
            "sitter_sheet_away_sitter_sheet" -> R.string.sitter_sheet_away_sitter_sheet
            "sitter_sheet_away_title" -> R.string.sitter_sheet_away_title
            "sitter_sheet_chart_check_it" -> R.string.sitter_sheet_chart_check_it
            "sitter_sheet_chart_date_format" -> R.string.sitter_sheet_chart_date_format
            "sitter_sheet_chart_how" -> R.string.sitter_sheet_chart_how
            "sitter_sheet_chart_key" -> R.string.sitter_sheet_chart_key
            "sitter_sheet_chart_no_check" -> R.string.sitter_sheet_chart_no_check
            "sitter_sheet_chart_plant" -> R.string.sitter_sheet_chart_plant
            "sitter_sheet_chart_weekday_format" -> R.string.sitter_sheet_chart_weekday_format
            "sitter_sheet_cuttings" -> R.plurals.sitter_sheet_cuttings
            "sitter_sheet_due_before_you_go" -> R.string.sitter_sheet_due_before_you_go
            "sitter_sheet_elsewhere" -> R.string.sitter_sheet_elsewhere
            "sitter_sheet_every_visit" -> R.string.sitter_sheet_every_visit
            "sitter_sheet_fine_until_back" -> R.string.sitter_sheet_fine_until_back
            "sitter_sheet_finger" -> R.string.sitter_sheet_finger
            "sitter_sheet_finger_inches" -> R.string.sitter_sheet_finger_inches
            "sitter_sheet_general_note" -> R.string.sitter_sheet_general_note
            "sitter_sheet_has_meter" -> R.string.sitter_sheet_has_meter
            "sitter_sheet_heading" -> R.string.sitter_sheet_heading
            "sitter_sheet_intro" -> R.string.sitter_sheet_intro
            "sitter_sheet_layout" -> R.string.sitter_sheet_layout
            "sitter_sheet_layout_chart" -> R.string.sitter_sheet_layout_chart
            "sitter_sheet_layout_labels" -> R.string.sitter_sheet_layout_labels
            "sitter_sheet_layout_visits" -> R.string.sitter_sheet_layout_visits
            "sitter_sheet_list_empty" -> R.string.sitter_sheet_list_empty
            "sitter_sheet_list_summary" -> R.string.sitter_sheet_list_summary
            "sitter_sheet_list_title" -> R.string.sitter_sheet_list_title
            "sitter_sheet_long_day_format" -> R.string.sitter_sheet_long_day_format
            "sitter_sheet_meter" -> R.string.sitter_sheet_meter
            "sitter_sheet_meter_at" -> R.string.sitter_sheet_meter_at
            "sitter_sheet_meter_in" -> R.string.sitter_sheet_meter_in
            "sitter_sheet_meter_where" -> R.string.sitter_sheet_meter_where
            "sitter_sheet_method_steps_bottom" -> R.string.sitter_sheet_method_steps_bottom
            "sitter_sheet_method_steps_soak" -> R.string.sitter_sheet_method_steps_soak
            "sitter_sheet_method_steps_top" -> R.string.sitter_sheet_method_steps_top
            "sitter_sheet_no_check_needed" -> R.string.sitter_sheet_no_check_needed
            "sitter_sheet_no_pace" -> R.string.sitter_sheet_no_pace
            "sitter_sheet_no_reading" -> R.string.sitter_sheet_no_reading
            "sitter_sheet_no_reading_inches" -> R.string.sitter_sheet_no_reading_inches
            "sitter_sheet_not_said" -> R.string.sitter_sheet_not_said
            "sitter_sheet_nothing_to_check" -> R.string.sitter_sheet_nothing_to_check
            "sitter_sheet_options_label" -> R.string.sitter_sheet_options_label
            "sitter_sheet_own_words" -> R.string.sitter_sheet_own_words
            "sitter_sheet_own_words_label" -> R.string.sitter_sheet_own_words_label
            "sitter_sheet_pace_every_visit" -> R.string.sitter_sheet_pace_every_visit
            "sitter_sheet_pace_in_water" -> R.string.sitter_sheet_pace_in_water
            "sitter_sheet_pace_known" -> R.string.sitter_sheet_pace_known
            "sitter_sheet_pace_reservoir" -> R.string.sitter_sheet_pace_reservoir
            "sitter_sheet_pace_unknown" -> R.string.sitter_sheet_pace_unknown
            "sitter_sheet_page_title" -> R.string.sitter_sheet_page_title
            "sitter_sheet_paper_label" -> R.string.sitter_sheet_paper_label
            "sitter_sheet_print" -> R.string.sitter_sheet_print
            "sitter_sheet_share_failed" -> R.string.sitter_sheet_share_failed
            "sitter_sheet_short_day_format" -> R.string.sitter_sheet_short_day_format
            "sitter_sheet_show" -> R.string.sitter_sheet_show
            "sitter_sheet_show_how" -> R.string.sitter_sheet_show_how
            "sitter_sheet_show_places" -> R.string.sitter_sheet_show_places
            "sitter_sheet_steps_heading" -> R.string.sitter_sheet_steps_heading
            "sitter_sheet_text_check_on" -> R.string.sitter_sheet_text_check_on
            "sitter_sheet_text_how" -> R.string.sitter_sheet_text_how
            "sitter_sheet_text_note" -> R.string.sitter_sheet_text_note
            "sitter_sheet_text_visit" -> R.string.sitter_sheet_text_visit
            "sitter_sheet_text_where" -> R.string.sitter_sheet_text_where
            "sitter_sheet_title" -> R.string.sitter_sheet_title
            "sitter_sheet_to_check" -> R.string.sitter_sheet_to_check
            "sitter_sheet_top_up_only" -> R.string.sitter_sheet_top_up_only
            "sitter_sheet_top_up_reservoir" -> R.string.sitter_sheet_top_up_reservoir
            "sitter_sheet_top_up_reservoir_to" -> R.string.sitter_sheet_top_up_reservoir_to
            "sitter_sheet_top_up_water" -> R.string.sitter_sheet_top_up_water
            "sitter_sheet_use_demineralised" -> R.string.sitter_sheet_use_demineralised
            "sitter_sheet_use_rain" -> R.string.sitter_sheet_use_rain
            "sitter_sheet_usual_way" -> R.string.sitter_sheet_usual_way
            "sitter_sheet_usual_way_label" -> R.string.sitter_sheet_usual_way_label
            "sitter_sheet_visit_every_day" -> R.string.sitter_sheet_visit_every_day
            "sitter_sheet_visit_every_three" -> R.string.sitter_sheet_visit_every_three
            "sitter_sheet_visit_every_two" -> R.string.sitter_sheet_visit_every_two
            "sitter_sheet_visit_twice_aweek" -> R.string.sitter_sheet_visit_twice_aweek
            "sitter_sheet_visit_weekly" -> R.string.sitter_sheet_visit_weekly
            "sitter_sheet_visits" -> R.string.sitter_sheet_visits
            "sitter_sheet_visits_every_three" -> R.string.sitter_sheet_visits_every_three
            "sitter_sheet_visits_every_two" -> R.string.sitter_sheet_visits_every_two
            "sitter_sheet_visits_none" -> R.string.sitter_sheet_visits_none
            "sitter_sheet_visits_twice_aweek" -> R.string.sitter_sheet_visits_twice_aweek
            "sitter_sheet_visits_weekly" -> R.string.sitter_sheet_visits_weekly
            "sitter_sheet_watered_how" -> R.string.sitter_sheet_watered_how
            "sitter_sheet_weight_both" -> R.string.sitter_sheet_weight_both
            "sitter_sheet_weight_dry" -> R.string.sitter_sheet_weight_dry
            "sitter_sheet_weight_watered" -> R.string.sitter_sheet_weight_watered
            "today_format_day_month" -> R.string.today_format_day_month
            "wishes_share_copied" -> R.string.wishes_share_copied
            "wishes_wishlist_share_as_text" -> R.string.wishes_wishlist_share_as_text
            else -> error("Unknown sitter resource: " + resource)
        }

    override fun text(resource: String, vararg args: String) =
        context.getString(res(resource), *args)

    override fun count(resource: String, quantity: Int) =
        context.resources.getQuantityString(res(resource), quantity, quantity)

    override fun day(date: LocalDate, long: Boolean): String {
        val pattern =
            context
                .getString(
                    if (long) R.string.sitter_sheet_long_day_format
                    else R.string.today_format_day_month
                )
                .replace("dddd", "EEEE")
                .replace("ddd", "EEE")
        return java.time.LocalDate.parse(date.toString())
            .format(DateTimeFormatter.ofPattern(pattern, locale))
    }

    private fun number(v: Double, pattern: String) =
        java.text
            .DecimalFormat(pattern, java.text.DecimalFormatSymbols.getInstance(
                // The language of the texts, which is not the phone's when the app has no texts in that
                Locale.forLanguageTag(context.getString(R.string.today_language))))
            .format(v)

    override fun length(cm: Double) =
        number(if (inches) cm / 2.54 else cm, "0.##") +
            " " +
            (if (inches) context.getString(R.string.plant_form_unit_inch) else "cm")

    override fun weight(grams: Double) =
        number(if (inches) grams / 28.349523125 else grams, if (inches) "#,##0.0" else "#,##0.##") +
            " " +
            context.getString(
                if (inches) R.string.plant_form_unit_ounce else R.string.plant_page_grams
            )
}

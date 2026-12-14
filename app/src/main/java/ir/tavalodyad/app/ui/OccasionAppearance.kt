package ir.tavalodyad.app.ui

import ir.tavalodyad.app.R

internal object OccasionAppearance {
    fun icon(value: String): Int = when (value) {
        "تولد" -> R.drawable.ic_cake
        "سالگرد ازدواج", "سالگرد عقد" -> R.drawable.ic_ring
        "سالگرد نامزدی" -> R.drawable.ic_heart
        "سالگرد درگذشت" -> R.drawable.ic_remembrance
        else -> R.drawable.ic_calendar
    }
    fun description(value: String): String = when (value) {
        "تولد" -> "روز تولد عزیزان"
        "سالگرد ازدواج" -> "یادآوری روز ازدواج"
        "سالگرد نامزدی" -> "یادآوری روز نامزدی"
        "سالگرد عقد" -> "یادآوری روز عقد"
        "سالگرد درگذشت" -> "گرامیداشت یاد و خاطره"
        else -> "مناسبت شخصی شما"
    }
    fun categoryIcon(value: String): Int = when (value) {
        "همکاران" -> R.drawable.ic_work
        "خانواده", "بستگان", "دوستان" -> R.drawable.ic_group
        else -> R.drawable.ic_calendar
    }
}

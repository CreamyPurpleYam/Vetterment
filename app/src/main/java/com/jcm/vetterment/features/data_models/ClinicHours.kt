package com.jcm.vetterment.features.data_models

/** Fixed clinic office hours (daily). Booking times must fall inside this window. */
object ClinicHours {
    const val OPEN_HOUR = 8    // first bookable hour: 08:00
    const val CLOSE_HOUR = 17  // last bookable hour: 17:00 (inclusive)

    /** "08:00 to 17:00" for user-facing messages. */
    fun hoursLabel(): String =
        "%02d:00 to %02d:00".format(OPEN_HOUR, CLOSE_HOUR)
}

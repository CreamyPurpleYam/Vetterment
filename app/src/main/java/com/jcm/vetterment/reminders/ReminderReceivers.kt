package com.jcm.vetterment.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Fires at a dose time: shows the reminder and arms the next dose. */
class PrescriptionReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PrescriptionReminders.ACTION_FIRE) return
        val id = intent.getStringExtra(PrescriptionReminders.EXTRA_ID) ?: return
        PrescriptionReminders.onAlarm(context, id)
    }
}

/** Fires at an appointment reminder time: shows it and arms the next one. */
class AppointmentReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AppointmentReminders.ACTION_FIRE) return
        val id = intent.getStringExtra(AppointmentReminders.EXTRA_ID) ?: return
        AppointmentReminders.onAlarm(context, id, intent.getStringExtra(AppointmentReminders.EXTRA_KIND))
    }
}

/** Alarms are cleared on reboot, app update and clock changes; re-arm them from local storage. */
class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> {
                PrescriptionReminders.rescheduleAll(context)
                AppointmentReminders.rescheduleAll(context)
            }
        }
    }
}

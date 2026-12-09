package com.jcm.vetterment.reminders

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.jcm.vetterment.MainActivity
import com.jcm.vetterment.features.components.DisplayFormat
import com.jcm.vetterment.features.data_models.Appointment
import com.jcm.vetterment.supabase.GetAppointmentData
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * In-app reminders for a pet owner's appointments, built like
 * [PrescriptionReminders]: the owner's bookings are copied to local storage
 * whenever the app loads them, and one AlarmManager alarm per booking is kept
 * for its next reminder. Nothing goes to the phone calendar.
 *
 * Reminders (clinic time, Asia/Manila):
 *   PENDING / CONFIRMED : 9:00 AM the day before ("visit tomorrow, arrive by 4:45 PM")
 *                         and 4:45 PM on the day ("couldn't make it? reschedule within 7 days")
 *   EXPIRED             : 2 days and 1 day before the reschedule deadline
 * Plus one-off notices on sync when a refund is sent back to PayPal.
 */
object AppointmentReminders {

    const val ACTION_FIRE = "com.jcm.vetterment.action.APPOINTMENT_REMINDER"
    const val EXTRA_ID = "appointment_id"
    const val EXTRA_KIND = "kind"
    private const val CHANNEL_ID = "appointment_reminders"
    private const val PREFS = "appointment_reminders"
    private const val KEY_ENTRIES = "entries"
    private const val KEY_POPUP_SHOWN = "expired_popup_shown"
    private val CLINIC_ZONE: ZoneId = ZoneId.of("Asia/Manila")
    private val REMIND_DAY_BEFORE_AT: LocalTime = LocalTime.of(9, 0)

    enum class Kind { DAY_BEFORE, CUTOFF, DEADLINE_2D, DEADLINE_1D }

    @Serializable
    data class Entry(
        val id: String,
        val petName: String,
        val type: String,
        val date: String,
        val status: String,
        val paymentStatus: String,
        val rescheduleDeadline: String? = null
    )

    private val json = Json { ignoreUnknownKeys = true }

    // ─── Public API ─────────────────────────────────────────────────────────

    /**
     * Replaces the stored reminders with the owner's [appointments] and re-arms
     * the alarms; stale ones (cancelled, checked in, finished) are cancelled.
     * Also posts a one-off notice when a refund was sent since the last sync.
     */
    fun sync(context: Context, appointments: List<Appointment>, petNames: Map<String, String>) {
        val app = context.applicationContext
        ensureChannel(app)
        val stored = loadEntries(app)
        val fresh = appointments.mapNotNull { toEntry(it, petNames[it.pet_id]) }.associateBy { it.id }

        appointments.forEach { appt ->
            val id = appt.id ?: return@forEach
            val before = stored[id]
            if (appt.isRefunded && before != null && before.paymentStatus != Appointment.PAYMENT_REFUNDED) {
                notify(
                    app, id.hashCode() + 7,
                    "Refund sent to your PayPal",
                    "Your ₱${GetAppointmentData.doctorFee(appt.appointment_type)} doctor's fee for " +
                        "${petNames[appt.pet_id] ?: "your pet"}'s missed visit was refunded. It can take a few days to show in PayPal."
                )
            }
        }

        (stored.keys - fresh.keys).forEach { cancelAlarm(app, it) }
        // Keep refund-tracking entries for bookings still waiting for a refund.
        val tracked = appointments.filter { it.isRefundRequested }.mapNotNull { trackingEntry(it, petNames[it.pet_id]) }
            .associateBy { it.id }
        saveEntries(app, tracked + fresh)
        fresh.values.forEach { schedule(app, it) }
    }

    /** Updates one booking after a reschedule or cancel on this phone. */
    fun upsert(context: Context, appointment: Appointment, petName: String?) {
        val app = context.applicationContext
        val id = appointment.id ?: return
        val entries = loadEntries(app).toMutableMap()
        val entry = toEntry(appointment, petName)
        if (entry == null) {
            cancelAlarm(app, id)
            trackingEntry(appointment, petName)?.let { entries[id] = it } ?: entries.remove(id)
        } else {
            entries[id] = entry
            schedule(app, entry)
        }
        saveEntries(app, entries)
    }

    fun rescheduleAll(context: Context) {
        val app = context.applicationContext
        loadEntries(app).values.forEach { schedule(app, it) }
    }

    fun clearAll(context: Context) {
        val app = context.applicationContext
        loadEntries(app).keys.forEach { cancelAlarm(app, it) }
        prefs(app).edit().clear().apply()
    }

    /** Called by the receiver: show the reminder that fired, then arm the next one. */
    fun onAlarm(context: Context, appointmentId: String, kindName: String?) {
        val app = context.applicationContext
        val entry = loadEntries(app)[appointmentId] ?: return
        val kind = kindName?.let { runCatching { Kind.valueOf(it) }.getOrNull() }
        if (kind != null) {
            when (kind) {
                Kind.DAY_BEFORE -> if (entry.isUpcoming()) notify(
                    app, entry.id.hashCode(),
                    "Visit tomorrow: bring ${entry.petName} to PetHub",
                    "${DisplayFormat.label(entry.type)} on ${DisplayFormat.date(entry.date)}. Walk-ins are seen " +
                        "first-come, first-served; please arrive by ${Appointment.CLINIC_CUTOFF_LABEL}."
                )
                Kind.CUTOFF -> if (entry.isUpcoming()) notify(
                    app, entry.id.hashCode(),
                    "Couldn't make it today?",
                    "If ${entry.petName} wasn't seen today, the booking expires at ${Appointment.CLINIC_CUTOFF_LABEL}. " +
                        "You can pick a new date within ${Appointment.RESCHEDULE_WINDOW_DAYS} days at no extra charge."
                )
                Kind.DEADLINE_2D, Kind.DEADLINE_1D -> if (entry.status == Appointment.STATUS_EXPIRED) {
                    val days = if (kind == Kind.DEADLINE_2D) "2 days" else "1 day"
                    notify(
                        app, entry.id.hashCode(),
                        "$days left to reschedule ${entry.petName}'s visit",
                        buildString {
                            append("Pick a new date by ${DisplayFormat.dateTime(entry.rescheduleDeadline)} or the booking will be cancelled.")
                            if (entry.paymentStatus == Appointment.PAYMENT_PAID) {
                                append(" Your fee carries over if you reschedule; if it's cancelled it's refunded to your PayPal after staff approve it.")
                            }
                        }
                    )
                }
            }
        }
        schedule(app, entry, afterMillis = System.currentTimeMillis() + 60_000)
    }

    /** True once per expired booking: the dashboard shows its pop-up the first time. */
    fun shouldShowExpiredPopup(context: Context, appointmentId: String): Boolean =
        appointmentId !in prefs(context.applicationContext).getStringSet(KEY_POPUP_SHOWN, emptySet()).orEmpty()

    fun markExpiredPopupShown(context: Context, appointmentId: String) {
        val p = prefs(context.applicationContext)
        val shown = p.getStringSet(KEY_POPUP_SHOWN, emptySet()).orEmpty() + appointmentId
        p.edit().putStringSet(KEY_POPUP_SHOWN, shown).apply()
    }

    // ─── Functions ──────────────────────────────────────────────────────────

    private fun Entry.isUpcoming() = status in listOf("PENDING", "CONFIRMED", "RESCHEDULED")

    /** An entry with reminders to schedule, or null when the booking needs none. */
    private fun toEntry(appt: Appointment, petName: String?): Entry? {
        val id = appt.id ?: return null
        val upcoming = appt.status in listOf("PENDING", "CONFIRMED", "RESCHEDULED") &&
            appt.payment_status != Appointment.PAYMENT_UNPAID
        if (!upcoming && !appt.isExpired) return null
        return Entry(
            id = id,
            petName = petName ?: "your pet",
            type = appt.appointment_type,
            date = appt.appointment_date.take(10),
            status = appt.status,
            paymentStatus = appt.payment_status,
            rescheduleDeadline = appt.reschedule_deadline
        )
    }

    /** No alarms; kept only to notice when a pending refund is sent. */
    private fun trackingEntry(appt: Appointment, petName: String?): Entry? {
        val id = appt.id ?: return null
        if (!appt.isRefundRequested) return null
        return Entry(id, petName ?: "your pet", appt.appointment_type, appt.appointment_date.take(10), appt.status, appt.payment_status)
    }

    /** Reminder times for an entry, epoch millis, in order. */
    internal fun fireTimes(entry: Entry): List<Pair<Long, Kind>> {
        if (entry.isUpcoming()) {
            val date = runCatching { LocalDate.parse(entry.date) }.getOrNull() ?: return emptyList()
            val dayBefore = date.minusDays(1).atTime(REMIND_DAY_BEFORE_AT).atZone(CLINIC_ZONE).toInstant().toEpochMilli()
            val cutoff = date.atTime(Appointment.CLINIC_CUTOFF_HOUR, Appointment.CLINIC_CUTOFF_MINUTE)
                .atZone(CLINIC_ZONE).toInstant().toEpochMilli()
            return listOf(dayBefore to Kind.DAY_BEFORE, cutoff to Kind.CUTOFF)
        }
        if (entry.status == Appointment.STATUS_EXPIRED) {
            val deadline = Appointment.parseTimestamp(entry.rescheduleDeadline) ?: return emptyList()
            val day = 24L * 60 * 60 * 1000
            return listOf(deadline - 2 * day to Kind.DEADLINE_2D, deadline - day to Kind.DEADLINE_1D)
        }
        return emptyList()
    }

    private fun schedule(context: Context, entry: Entry, afterMillis: Long = System.currentTimeMillis()) {
        val next = fireTimes(entry).firstOrNull { it.first > afterMillis }
        if (next == null) {
            cancelAlarm(context, entry.id)
            return
        }
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = alarmIntent(context, entry.id, next.second)
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        try {
            if (canExact) alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.first, pending)
            else alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.first, pending)
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.first, pending)
        }
    }

    private fun notify(context: Context, notificationId: Int, title: String, body: String) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Notification permission was revoked; nothing to show.
        }
    }

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Appointment reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Visit reminders, missed visits and refunds"
            }
        )
    }

    private fun alarmIntent(context: Context, appointmentId: String, kind: Kind? = null): PendingIntent =
        PendingIntent.getBroadcast(
            context, 0,
            Intent(context, AppointmentReminderReceiver::class.java)
                .setAction(ACTION_FIRE)
                .setData(Uri.parse("vetterment://appointment/$appointmentId"))
                .putExtra(EXTRA_ID, appointmentId)
                .apply { kind?.let { putExtra(EXTRA_KIND, it.name) } },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun cancelAlarm(context: Context, appointmentId: String) {
        context.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(context, appointmentId))
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun loadEntries(context: Context): Map<String, Entry> =
        prefs(context).getString(KEY_ENTRIES, null)?.let {
            runCatching { json.decodeFromString<List<Entry>>(it) }.getOrNull()
        }.orEmpty().associateBy { it.id }

    private fun saveEntries(context: Context, entries: Map<String, Entry>) {
        prefs(context).edit().putString(KEY_ENTRIES, json.encodeToString(entries.values.toList())).apply()
    }
}

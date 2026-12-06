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
import com.jcm.vetterment.features.data_models.Pet
import com.jcm.vetterment.features.data_models.Prescription
import com.jcm.vetterment.supabase.GetPrescriptionData
import com.jcm.vetterment.supabase.PrescriptionSchedule
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * In-app dose reminders for pet owners' prescriptions.
 *
 * Reminders are mandatory: every current prescription with dose times gets
 * one, with no per-medicine switch. The owner's current prescriptions are
 * copied to local storage whenever the app loads them, and one AlarmManager
 * alarm per prescription is kept for its next dose. When it fires, PrescriptionReminderReceiver shows a notification
 * and schedules the following dose. Everything after the sync is local, so
 * reminders fire offline; ReminderBootReceiver re-arms them after a reboot.
 * Nothing is added to the phone's calendar.
 */
object PrescriptionReminders {

    const val ACTION_FIRE = "com.jcm.vetterment.action.PRESCRIPTION_REMINDER"
    const val EXTRA_ID = "prescription_id"
    private const val CHANNEL_ID = "prescription_reminders"
    private const val PREFS = "prescription_reminders"
    private const val KEY_ENTRIES = "entries"

    @Serializable
    data class Entry(
        val id: String,
        val petId: String,
        val petName: String,
        val medicine: String,
        val dose: String,
        val instructions: String? = null,
        val times: List<String>,
        val startDate: String,
        val endDate: String? = null
    )

    private val json = Json { ignoreUnknownKeys = true }

    // ─── Public API ─────────────────────────────────────────────────────────

    /**
     * Replaces the stored reminders of [petIds] with [prescriptions] and re-arms
     * their alarms. Prescriptions without dose times, stopped or finished ones
     * get no reminder; their alarms are cancelled.
     */
    fun sync(context: Context, petIds: Collection<String>, prescriptions: List<Prescription>, petNames: Map<String, String>) {
        val app = context.applicationContext
        ensureChannel(app)
        val today = LocalDate.now()
        val stored = loadEntries(app)
        val fresh = prescriptions.mapNotNull { p ->
            val id = p.id ?: return@mapNotNull null
            if (p.pet_id !in petIds || !PrescriptionSchedule.isCurrent(p, today) || p.dose_times.isEmpty()) return@mapNotNull null
            Entry(
                id = id,
                petId = p.pet_id,
                petName = petNames[p.pet_id] ?: "your pet",
                medicine = p.medicine_name,
                dose = p.dose,
                instructions = p.instructions?.takeIf { it.isNotBlank() },
                times = p.dose_times,
                startDate = p.start_date.take(10),
                endDate = PrescriptionSchedule.endDate(p)?.toString()
            )
        }.associateBy { it.id }
        val kept = stored.filterValues { it.petId !in petIds }
        (stored.keys - kept.keys - fresh.keys).forEach { cancelAlarm(app, it) }
        saveEntries(app, kept + fresh)
        fresh.values.forEach { schedule(app, it) }
    }

    /**
     * Loads the owner's prescriptions for [pets] and syncs the reminders. Returns
     * null if the load failed, leaving the existing reminders armed, so a network
     * error never cancels them.
     */
    suspend fun refresh(context: Context, pets: List<Pet>): List<Prescription>? {
        val petIds = pets.mapNotNull { it.id }
        return try {
            GetPrescriptionData.getPrescriptionsForPets(petIds, reportFailure = true).also { loaded ->
                sync(context, petIds, loaded, pets.mapNotNull { p -> p.id?.let { it to p.name } }.toMap())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /** Re-arms every stored reminder (after reboot, app update or a clock change). */
    fun rescheduleAll(context: Context) {
        val app = context.applicationContext
        loadEntries(app).values.forEach { schedule(app, it) }
    }

    /** Removes every reminder (on sign-out, so the next account doesn't get them). */
    fun clearAll(context: Context) {
        val app = context.applicationContext
        loadEntries(app).keys.forEach { cancelAlarm(app, it) }
        prefs(app).edit().clear().apply()
    }

    /** Called by the receiver when an alarm fires: notify, then arm the next dose. */
    fun onAlarm(context: Context, prescriptionId: String) {
        val app = context.applicationContext
        val entry = loadEntries(app)[prescriptionId] ?: return
        val today = LocalDate.now()
        val start = parseDate(entry.startDate)
        val end = entry.endDate?.let { parseDate(it) }
        if (start != null && !today.isBefore(start) && (end == null || !today.isAfter(end))) {
            showNotification(app, entry)
        }
        // Look a minute ahead so a slightly early alarm doesn't re-arm the same dose.
        schedule(app, entry, after = ZonedDateTime.now().plusMinutes(1))
    }

    fun areNotificationsAllowed(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    // ─── Functions ──────────────────────────────────────────────────────────

    private fun schedule(context: Context, entry: Entry, after: ZonedDateTime = ZonedDateTime.now()) {
        val next = nextDose(entry, after)
        if (next == null) {
            cancelAlarm(context, entry.id)
            return
        }
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val pending = alarmIntent(context, entry.id)
        val triggerAt = next.toInstant().toEpochMilli()
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        try {
            if (canExact) alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            else alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
        }
    }

    /** First dose time strictly after [after], within the prescription's dates. */
    internal fun nextDose(entry: Entry, after: ZonedDateTime): ZonedDateTime? {
        val zone = ZoneId.systemDefault()
        val times = entry.times.mapNotNull { runCatching { LocalTime.parse(it.take(5)) }.getOrNull() }.sorted()
        if (times.isEmpty()) return null
        val start = parseDate(entry.startDate) ?: return null
        val end = entry.endDate?.let { parseDate(it) }
        var day = maxOf(start, after.withZoneSameInstant(zone).toLocalDate())
        repeat(3) {
            if (end != null && day.isAfter(end)) return null
            times.forEach { time ->
                val candidate = day.atTime(time).atZone(zone)
                if (candidate.isAfter(after)) return candidate
            }
            day = day.plusDays(1)
        }
        return null
    }

    private fun showNotification(context: Context, entry: Entry) {
        if (!areNotificationsAllowed(context)) return
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val body = listOfNotNull("${entry.medicine}, ${entry.dose}", entry.instructions).joinToString(". ")
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Time for ${entry.petName}'s medicine")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(entry.id.hashCode(), notification)
        } catch (_: SecurityException) {
            // Notification permission was revoked; nothing to show.
        }
    }

    /** Creates the reminder notification channel; safe to call repeatedly. */
    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Medicine reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Reminders to give your pet's prescribed medicine"
            }
        )
    }

    private fun alarmIntent(context: Context, prescriptionId: String): PendingIntent =
        PendingIntent.getBroadcast(
            context, 0,
            Intent(context, PrescriptionReminderReceiver::class.java)
                .setAction(ACTION_FIRE)
                .setData(Uri.parse("vetterment://prescription/$prescriptionId"))
                .putExtra(EXTRA_ID, prescriptionId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun cancelAlarm(context: Context, prescriptionId: String) {
        context.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(context, prescriptionId))
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun loadEntries(context: Context): Map<String, Entry> =
        prefs(context).getString(KEY_ENTRIES, null)?.let {
            runCatching { json.decodeFromString<List<Entry>>(it) }.getOrNull()
        }.orEmpty().associateBy { it.id }

    private fun saveEntries(context: Context, entries: Map<String, Entry>) {
        prefs(context).edit().putString(KEY_ENTRIES, json.encodeToString(entries.values.toList())).apply()
    }

    private fun parseDate(value: String): LocalDate? = runCatching { LocalDate.parse(value.take(10)) }.getOrNull()
}

package org.fossify.calendar.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import org.fossify.calendar.extensions.eventsDB
import org.fossify.calendar.extensions.isTaskCompleted
import org.fossify.calendar.extensions.notifyEvent
import org.fossify.calendar.extensions.scheduleNextEventReminder
import org.fossify.calendar.extensions.updateListWidget
import org.fossify.calendar.helpers.EVENT_ID
import org.fossify.calendar.helpers.EVENT_OCCURRENCE_TS
import org.fossify.calendar.helpers.Formatter
import org.fossify.calendar.helpers.REMINDER_NOTIFICATION
import org.fossify.calendar.helpers.getNowSeconds
import org.fossify.calendar.models.Event
import org.fossify.commons.helpers.ensureBackgroundThread

class NotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakelock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "simplecalendar:notificationreceiver")
        wakelock.acquire(3000)

        ensureBackgroundThread {
            handleIntent(context, intent)
        }
    }

    private fun handleIntent(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EVENT_ID, -1L)
        if (id != -1L) {
            context.updateListWidget()
            val event = context.eventsDB.getEventOrTaskWithId(id)
            if (
                event == null
                || event.getReminders().none { it.type == REMINDER_NOTIFICATION }
                || event.isAttendeeInviteDeclined()
            ) {
                return
            }

            val occurrenceTS = intent.getLongExtra(EVENT_OCCURRENCE_TS, -1L)
            val isCompletedTask = event.isTask() && context.isTaskCompleted(
                if (occurrenceTS != -1L) event.copy(startTS = occurrenceTS) else event
            )
            if (!isCompletedTask && shouldNotifyOccurrence(event, occurrenceTS, getNowSeconds())) {
                context.notifyEvent(event)
            }
            context.scheduleNextEventReminder(event, false)
        }
    }

    companion object {
        private const val EARLY_TOLERANCE_SECONDS = 120L

        internal fun shouldNotifyOccurrence(
            event: Event,
            occurrenceTS: Long,
            nowSeconds: Long
        ): Boolean {
            val validReminders = event.getReminders().filter { it.type == REMINDER_NOTIFICATION }
            if (validReminders.isEmpty() || event.isAttendeeInviteDeclined()) {
                return false
            }

            if (event.repeatInterval == 0 && occurrenceTS != -1L && occurrenceTS != event.startTS) {
                return false
            }

            if (event.repeatInterval != 0 && occurrenceTS != -1L && event.repeatLimit > 0 && occurrenceTS > event.repeatLimit) {
                return false
            }

            val targetStartTS = if (occurrenceTS != -1L) occurrenceTS else event.startTS
            if (event.repetitionExceptions.contains(Formatter.getDayCodeFromTS(targetStartTS))) {
                return false
            }

            val occurrenceEvent = if (occurrenceTS != -1L) event.copy(startTS = occurrenceTS) else event
            val occurrenceStartTS = occurrenceEvent.getEventStartTS()
            return validReminders.any { reminder ->
                val reminderTS = occurrenceStartTS - reminder.minutes * 60L
                nowSeconds >= reminderTS - EARLY_TOLERANCE_SECONDS
            }
        }
    }
}

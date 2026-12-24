package org.fossify.calendar

import org.fossify.calendar.extensions.seconds
import org.fossify.calendar.extensions.toUtcAllDayEvent
import org.fossify.calendar.helpers.CALDAV
import org.fossify.calendar.helpers.CalDAVHelper
import org.fossify.calendar.helpers.FLAG_ALL_DAY
import org.fossify.calendar.helpers.Formatter
import org.fossify.calendar.helpers.MONTH
import org.fossify.calendar.helpers.Parser
import org.fossify.calendar.helpers.REMINDER_NOTIFICATION
import org.fossify.calendar.helpers.REPEAT_ORDER_WEEKDAY
import org.fossify.calendar.helpers.REPEAT_ORDER_WEEKDAY_USE_LAST
import org.fossify.calendar.helpers.SOURCE_CONTACT_ANNIVERSARY
import org.fossify.calendar.helpers.SOURCE_CONTACT_BIRTHDAY
import org.fossify.calendar.helpers.SOURCE_IMPORTED_ICS
import org.fossify.calendar.helpers.SOURCE_SIMPLE_CALENDAR
import org.fossify.calendar.helpers.WEEK
import org.fossify.calendar.models.Event
import org.fossify.calendar.receivers.NotificationReceiver
import org.joda.time.DateTime
import org.joda.time.DateTimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CalendarBugFixesTest {
    private lateinit var originalZone: DateTimeZone

    @Before
    fun setUp() {
        originalZone = DateTimeZone.getDefault()
    }

    @After
    fun tearDown() {
        DateTimeZone.setDefault(originalZone)
    }

    @Test
    fun caldavSourceGuardPreventsDeletingNonCaldavEvents() {
        val birthday = Event(id = null, source = SOURCE_CONTACT_BIRTHDAY, importId = "contact-birthday-42")
        val anniversary = Event(id = null, source = SOURCE_CONTACT_ANNIVERSARY, importId = "contact-anniversary-99")
        val importedIcs = Event(id = null, source = SOURCE_IMPORTED_ICS, importId = "ics-event-123")
        val local = Event(id = null, source = SOURCE_SIMPLE_CALENDAR, importId = "local-456")
        val caldav = Event(id = null, source = "$CALDAV-3", importId = "$CALDAV-3-789")

        assertFalse(birthday.isCalDAVEvent())
        assertEquals(0L, birthday.getCalDAVEventId())

        assertFalse(anniversary.isCalDAVEvent())
        assertEquals(0L, anniversary.getCalDAVEventId())

        assertFalse(importedIcs.isCalDAVEvent())
        assertEquals(0L, importedIcs.getCalDAVEventId())

        assertFalse(local.isCalDAVEvent())
        assertEquals(0L, local.getCalDAVEventId())

        assertTrue(caldav.isCalDAVEvent())
        assertEquals(789L, caldav.getCalDAVEventId())
    }

    @Test
    fun allDayEventPreservesLastDayAcrossMidnightDstFallback() {
        // America/Santiago falls back at midnight between 2026-04-04 and 2026-04-05 (25-hour day)
        val santiago = DateTimeZone.forID("America/Santiago")
        DateTimeZone.setDefault(santiago)

        val startLocal = DateTime(2026, 4, 4, 0, 0, santiago)
        val endLocalNoon = DateTime(2026, 4, 4, 12, 0, santiago)
        val event = Event(
            id = null,
            startTS = startLocal.seconds(),
            endTS = endLocalNoon.seconds(),
            flags = FLAG_ALL_DAY,
            timeZone = santiago.id
        )

        event.toUtcAllDayEvent()

        val expectedStartUtc = DateTime(2026, 4, 4, 0, 0, DateTimeZone.UTC).seconds()
        val expectedEndUtc = DateTime(2026, 4, 5, 0, 0, DateTimeZone.UTC).seconds()
        assertEquals(DateTimeZone.UTC.id, event.timeZone)
        assertEquals(expectedStartUtc, event.startTS)
        assertEquals(expectedEndUtc, event.endTS)
    }

    @Test
    fun fourthWeekdayNotExportedAsLastWeekday() {
        val utc = DateTimeZone.UTC
        DateTimeZone.setDefault(utc)

        // 2026-02-23 is the 4th Monday AND the last Monday of February 2026
        val fourthMondayTS = DateTime(2026, 2, 23, 9, 0, utc).seconds()
        val parser = Parser()

        val nthEvent = Event(
            id = null,
            startTS = fourthMondayTS,
            repeatInterval = MONTH,
            repeatRule = REPEAT_ORDER_WEEKDAY
        )
        val lastEvent = Event(
            id = null,
            startTS = fourthMondayTS,
            repeatInterval = MONTH,
            repeatRule = REPEAT_ORDER_WEEKDAY_USE_LAST
        )

        val nthCode = parser.getRepeatCode(nthEvent)
        val lastCode = parser.getRepeatCode(lastEvent)

        assertTrue("Expected BYDAY=4MO, got: $nthCode", nthCode.contains("BYDAY=4MO"))
        assertTrue("Expected BYDAY=-1MO, got: $lastCode", lastCode.contains("BYDAY=-1MO"))
    }

    @Test
    fun notificationReceiverChecksOccurrenceExceptionDateAndDueTime() {
        val utc = DateTimeZone.UTC
        DateTimeZone.setDefault(utc)

        val day1Start = DateTime(2026, 5, 1, 10, 0, utc).seconds()
        val day2Start = DateTime(2026, 5, 8, 10, 0, utc).seconds()
        val day2Code = Formatter.getDayCodeFromTS(day2Start)

        // Repeating event with 1-day reminder (1440 min); occurrence on day2 is deleted
        val repeatingEvent = Event(
            id = 10L,
            startTS = day1Start,
            endTS = day1Start + 3600,
            repeatInterval = WEEK,
            reminder1Minutes = 1440,
            reminder1Type = REMINDER_NOTIFICATION,
            repetitionExceptions = listOf(day2Code)
        )

        // Firing on day before day2 for the deleted day2 occurrence must be suppressed
        val day2ReminderFireTS = day2Start - 1440 * 60L
        assertFalse(
            NotificationReceiver.shouldNotifyOccurrence(repeatingEvent, day2Start, day2ReminderFireTS)
        )

        // Firing for day3 (non-excluded) when day2 is excluded must still notify
        val day3Start = DateTime(2026, 5, 15, 10, 0, utc).seconds()
        val day3ReminderFireTS = day3Start - 1440 * 60L
        assertTrue(
            NotificationReceiver.shouldNotifyOccurrence(repeatingEvent, day3Start, day3ReminderFireTS)
        )

        // Non-repeating event moved earlier: stale alarm with old occurrenceTS must be suppressed
        val movedEvent = Event(
            id = 20L,
            startTS = day1Start - 3600,
            endTS = day1Start,
            reminder1Minutes = 10,
            reminder1Type = REMINDER_NOTIFICATION
        )
        assertFalse(
            NotificationReceiver.shouldNotifyOccurrence(movedEvent, day1Start, day1Start - 600)
        )

        // Slightly early (60s) and Doze-delayed (15m) legitimate reminders must still notify
        val dueReminderTS = movedEvent.startTS - 600
        assertTrue(NotificationReceiver.shouldNotifyOccurrence(movedEvent, movedEvent.startTS, dueReminderTS - 60))
        assertTrue(NotificationReceiver.shouldNotifyOccurrence(movedEvent, movedEvent.startTS, dueReminderTS + 900))
        // Far too early (reminder moved later) must be suppressed
        assertFalse(NotificationReceiver.shouldNotifyOccurrence(movedEvent, movedEvent.startTS, dueReminderTS - 600))
    }

    @Test
    fun caldavComparisonPreservesRepetitionExceptions() {
        val stored = Event(
            id = 5L,
            startTS = 1700000000L,
            endTS = 1700003600L,
            title = "Standup",
            repeatInterval = WEEK,
            repetitionExceptions = listOf("20260508", "20260501"),
            lastUpdated = 123456L,
            source = "$CALDAV-1",
            importId = "$CALDAV-1-50"
        )
        val syncedUnchanged = stored.copy(
            id = null,
            lastUpdated = 0L,
            repetitionExceptions = listOf("20260501", "20260508")
        )
        val syncedAddedException = syncedUnchanged.copy(
            repetitionExceptions = listOf("20260501", "20260508", "20260515")
        )
        val syncedTitleChanged = syncedUnchanged.copy(title = "Daily Standup")

        assertFalse(CalDAVHelper.hasCalDAVEventChanged(stored, syncedUnchanged))
        assertTrue(CalDAVHelper.hasCalDAVEventChanged(stored, syncedAddedException))
        assertTrue(CalDAVHelper.hasCalDAVEventChanged(stored, syncedTitleChanged))
    }
}

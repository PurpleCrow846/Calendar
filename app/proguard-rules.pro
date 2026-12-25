-keep class org.fossify.calendar.models.** { *; }

# Custom reminder sounds are stored as Gson JSON (your_alarm_sounds); keep field names so saved sounds stay readable.
-keep class org.fossify.commons.models.AlarmSound { *; }

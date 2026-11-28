package io.github.gprot42.trupost.core.designsystem

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.ZoneId

/** "14:05" today, "Nov 3" this year, "3/11/2024" otherwise — following the device locale. */
@Composable
fun rememberShortDate(instant: Instant): String {
    val context = LocalContext.current
    return remember(instant) {
        val millis = instant.toEpochMilli()
        val flags = when {
            DateUtils.isToday(millis) -> DateUtils.FORMAT_SHOW_TIME
            instant.atZone(ZoneId.systemDefault()).year == java.time.Year.now().value ->
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_MONTH
            else -> DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NUMERIC_DATE
        }
        DateUtils.formatDateTime(context, millis, flags)
    }
}

/** Full date and time for message headers. */
@Composable
fun rememberLongDate(instant: Instant): String {
    val context = LocalContext.current
    return remember(instant) {
        DateUtils.formatDateTime(
            context,
            instant.toEpochMilli(),
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
        )
    }
}

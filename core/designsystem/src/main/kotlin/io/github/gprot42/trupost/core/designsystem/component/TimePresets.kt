package io.github.gprot42.trupost.core.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.gprot42.trupost.core.designsystem.R

/** Localised label for a time preset key (the names of core:data's TimeChoice). */
@Composable
fun timePresetLabel(key: String): String = stringResource(
    when (key) {
        "LATER_TODAY" -> R.string.time_later_today
        "THIS_EVENING" -> R.string.time_this_evening
        "TOMORROW" -> R.string.time_tomorrow
        "THIS_WEEKEND" -> R.string.time_this_weekend
        else -> R.string.time_next_week
    },
)

@Composable fun timePickLabel() = stringResource(R.string.time_pick)
@Composable fun timeOkLabel() = stringResource(R.string.time_ok)
@Composable fun timeCancelLabel() = stringResource(R.string.time_cancel)

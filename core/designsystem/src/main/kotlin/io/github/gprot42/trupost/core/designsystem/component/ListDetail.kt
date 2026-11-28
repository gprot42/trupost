package io.github.gprot42.trupost.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme

/** Width from which the list and the open conversation sit side by side (tablets, unfolded foldables). */
val TwoPaneMinWidth: Dp = 600.dp

/**
 * List on the left, detail on the right when there's room; otherwise just the list
 * (the caller navigates to the detail as a separate screen).
 */
@Composable
fun ListDetailLayout(
    list: @Composable () -> Unit,
    detail: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onTwoPaneChanged: (Boolean) -> Unit = {},
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val twoPane = maxWidth >= TwoPaneMinWidth
        LaunchedEffect(twoPane) { onTwoPaneChanged(twoPane) }
        if (!twoPane) {
            list()
        } else {
            // Keep the list at a comfortable reading width; the conversation gets the rest.
            val listWidth = (maxWidth * 0.4f).coerceIn(320.dp, 440.dp)
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(listWidth).fillMaxHeight()) { list() }
                Box(Modifier.width(1.dp).fillMaxHeight().background(MailTheme.colors.divider))
                Box(Modifier.weight(1f).fillMaxHeight()) { detail() }
            }
        }
    }
}

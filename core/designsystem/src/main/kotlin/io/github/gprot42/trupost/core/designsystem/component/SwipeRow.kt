package io.github.gprot42.trupost.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.designsystem.theme.Tint

/** What a swipe does, how it looks, and whether the row leaves the list afterwards. */
data class SwipeSpec(
    val label: String,
    val icon: ImageVector,
    val tint: Tint,
    /** True for archive/delete (row is removed); false for toggles (row springs back). */
    val dismisses: Boolean,
    val onSwipe: () -> Unit,
)

/**
 * A list row with labelled swipe actions on each side. Every swipe is also exposed as a TalkBack
 * custom action, so the gestures are never the only way to do something.
 */
@Composable
fun SwipeRow(
    startToEnd: SwipeSpec?,
    endToStart: SwipeSpec?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    // The swipe state is remembered per row, but the actions can change while the row is on screen
    // (a different swipe setting, or "ask before deleting"); always use the current ones.
    val currentStart by rememberUpdatedState(startToEnd)
    val currentEnd by rememberUpdatedState(endToStart)
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            val spec = when (value) {
                SwipeToDismissBoxValue.StartToEnd -> currentStart
                SwipeToDismissBoxValue.EndToStart -> currentEnd
                SwipeToDismissBoxValue.Settled -> null
            }
            spec?.onSwipe?.invoke()
            spec?.dismisses == true
        },
        positionalThreshold = { distance -> distance * 0.35f },
    )
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = startToEnd != null,
        enableDismissFromEndToStart = endToStart != null,
        modifier = modifier.semantics {
            customActions = listOfNotNull(startToEnd, endToStart).map { spec ->
                CustomAccessibilityAction(spec.label) { spec.onSwipe(); true }
            }
        },
        backgroundContent = {
            val spec = when (state.dismissDirection) {
                SwipeToDismissBoxValue.StartToEnd -> startToEnd
                SwipeToDismissBoxValue.EndToStart -> endToStart
                SwipeToDismissBoxValue.Settled -> null
            } ?: return@SwipeToDismissBox
            val alignEnd = state.dismissDirection == SwipeToDismissBoxValue.EndToStart
            Row(
                Modifier.fillMaxSize().background(spec.tint.container).padding(horizontal = Space.xl),
                horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(spec.icon, null, Modifier.size(22.dp), tint = spec.tint.content)
                Text(
                    spec.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = spec.tint.content,
                    modifier = Modifier.padding(start = Space.s),
                )
            }
        },
    ) {
        content()
    }
}

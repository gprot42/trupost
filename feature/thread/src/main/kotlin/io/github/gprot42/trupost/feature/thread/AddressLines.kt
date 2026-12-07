package io.github.gprot42.trupost.feature.thread

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import io.github.gprot42.trupost.core.designsystem.theme.Space

/**
 * Who a message is from and who it went to, one labelled line each with the addresses lined up in a column:
 * From, To and, when there is one, Cc. Long lists are cut after two lines.
 */
@Composable
fun AddressLines(from: String, to: String, cc: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(top = Space.xs)) {
        AddressLine(stringResource(R.string.thread_print_from), from)
        AddressLine(stringResource(R.string.thread_print_to), to)
        AddressLine(stringResource(R.string.thread_print_cc), cc)
    }
}

@Composable
private fun AddressLine(label: String, value: String) {
    if (value.isBlank()) return
    // Sized in text units, so the column still fits its labels at large font sizes.
    val labelWidth = with(LocalDensity.current) { LabelWidth.toDp() }
    Row(Modifier.semantics(mergeDescendants = true) {}.padding(vertical = LineGap)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.width(labelWidth),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val LabelWidth = 44.sp
private val LineGap = Space.xxs

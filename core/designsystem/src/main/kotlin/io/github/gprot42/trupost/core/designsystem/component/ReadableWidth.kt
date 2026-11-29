package io.github.gprot42.trupost.core.designsystem.component

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The widest settings, forms and text get on tablets: beyond it lines get hard to follow and controls drift apart. */
val ReadableMaxWidth: Dp = 720.dp

/**
 * Full width on phones; on wider screens (tablets, unfolded foldables, phones on their side) centred at no more
 * than [max], so a switch stays near its label and a line of text stays easy to follow.
 */
fun Modifier.readableWidth(max: Dp = ReadableMaxWidth): Modifier =
    fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max)

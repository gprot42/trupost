package io.github.gprot42.trupost.feature.compose

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.html.InlinePictures
import io.github.gprot42.trupost.core.model.DraftAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The pictures placed in the text, under it: each with the name its marker uses ("Picture 2"), so you can see
 * which is which, and a button to take it out (marker and all).
 */
@Composable
internal fun InlinePictureStrip(pictures: List<DraftAttachment>, onRemove: (DraftAttachment) -> Unit) {
    if (pictures.isEmpty()) return
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.l, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        pictures.forEach { picture ->
            val label = picture.contentId?.let(InlinePictures::markerFor)?.trim('[', ']') ?: picture.filename
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box {
                    val thumb by produceState<ImageBitmap?>(null, picture.path) { value = thumbnail(picture.path) }
                    Box(Modifier.size(ThumbSize).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                        thumb?.let { Image(it, contentDescription = label, contentScale = ContentScale.Crop, modifier = Modifier.size(ThumbSize)) }
                    }
                    IconButton(
                        onClick = { onRemove(picture) },
                        modifier = Modifier.align(Alignment.TopEnd).size(32.dp),
                    ) {
                        Box(Modifier.size(24.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))) {
                            Icon(
                                MailIcons.Close,
                                stringResource(R.string.compose_remove_attachment, label),
                                Modifier.size(16.dp).align(Alignment.Center),
                            )
                        }
                    }
                }
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private val ThumbSize = 88.dp
private const val ThumbPixels = 256

/** A small copy for the strip, read off the main thread. */
private suspend fun thumbnail(path: String): ImageBitmap? = withContext(Dispatchers.IO) {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= ThumbPixels) sample *= 2
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}

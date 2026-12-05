package com.pebblepile.android

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pebblepile.android.model.NoteAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun NoteAttachmentStrip(
    attachments: List<NoteAttachment>,
    onMessage: (String, PebbleFeedbackState) -> Unit,
    onRemove: ((NoteAttachment) -> Unit)? = null,
) {
    val context = LocalContext.current
    val files = remember(context) { NoteAttachmentFiles(context) }
    val external = LocalExternalLaunch.current
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    fun openDocument(item: NoteAttachment) {
        try {
            external.launch { files.open(item) }
        } catch (_: android.content.ActivityNotFoundException) {
            onMessage("本机没有可打开这个文件的应用", PebbleFeedbackState.FAILED)
        } catch (_: Exception) {
            onMessage("暂时无法打开这个附件", PebbleFeedbackState.FAILED)
        }
    }

    LazyRow(Modifier.fillMaxWidth().testTag(if (onRemove == null) "note_attachments" else "draft_attachments"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(attachments, key = { it.id }) { item ->
            val isImage = item.mimeType.startsWith("image/")
            val shape = RoundedCornerShape(12.dp)
            val width = if (isImage) 104.dp else 132.dp
            Box(Modifier.width(width)) {
                Column(Modifier.fillMaxWidth().testTag("attachment_${item.id}").clip(shape)
                    .background(PebbleVisuals.SurfaceMuted)
                    .clickable(role = Role.Button, onClickLabel = "预览附件") {
                        if (isImage) selectedId = item.id else openDocument(item)
                    }
                    .semantics { contentDescription = "预览 ${item.name}" }) {
                    if (isImage) {
                        val px = with(LocalDensity.current) { width.roundToPx() }
                        val image = attachmentBitmap(files, item, px)
                        Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) {
                            if (image == null) PebbleIcon(PebbleGlyph.Sources)
                            else Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        }
                    } else {
                        Box(Modifier.height(48.dp).padding(start = 8.dp), contentAlignment = Alignment.CenterStart) {
                            PebbleIcon(PebbleGlyph.Sources)
                        }
                    }
                    PebbleText(item.name, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (onRemove != null) {
                    Box(Modifier.align(Alignment.TopEnd).size(48.dp).clip(CircleShape)
                        .clickable(role = Role.Button) { onRemove(item) }
                        .semantics { contentDescription = "移除 ${item.name}" }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size(28.dp).background(nightPalette.Content, CircleShape), contentAlignment = Alignment.Center) {
                            PebbleIcon(PebbleGlyph.Close, Modifier.size(18.dp), color = nightPalette.Moss)
                        }
                    }
                }
            }
        }
    }

    val selected = attachments.find { it.id == selectedId }
    if (selected != null) {
        PebbleSheet(selected.name, { selectedId = null }) {
            val viewport = LocalConfiguration.current
            val height = (viewport.screenHeightDp * .5f).dp
            val px = with(LocalDensity.current) { maxOf(height.roundToPx(), viewport.screenWidthDp.dp.roundToPx()) }
            val image = attachmentBitmap(files, selected, px.coerceIn(128, 2048))
            Box(Modifier.fillMaxWidth().height(height), contentAlignment = Alignment.Center) {
                if (image != null) Image(image.asImageBitmap(), selected.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else PebbleIcon(PebbleGlyph.Sources)
            }
            PebbleText(Formatter.formatShortFileSize(context, selected.sizeBytes), style = MaterialTheme.typography.labelMedium)
            PebbleLink("在其他应用打开", { openDocument(selected) })
        }
    }
}

@Composable
private fun attachmentBitmap(files: NoteAttachmentFiles, item: NoteAttachment, size: Int): Bitmap? {
    var image by remember(files, item.id, size) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(files, item.id, size) {
        image = try {
            withContext(Dispatchers.IO) { files.thumbnail(item, size) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    return image
}

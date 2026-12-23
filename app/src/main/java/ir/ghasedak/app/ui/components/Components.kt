package ir.ghasedak.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ir.ghasedak.app.ui.theme.CardRadius
import ir.ghasedak.app.ui.theme.LocalG
import ir.ghasedak.app.ui.theme.SmallRadius
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun GCard(
    modifier: Modifier = Modifier,
    padding: Dp = 18.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val c = LocalG.current
    val shape = RoundedCornerShape(CardRadius)
    var base = modifier.fillMaxWidth()
    if (onClick != null) base = base.clip(shape).clickable { onClick() }
    Surface(
        modifier = base,
        shape = shape,
        color = c.surface,
        border = BorderStroke(1.dp, c.stroke)
    ) {
        Column(Modifier.padding(padding), content = content)
    }
}

@Composable
fun SectionHeader(
    title: String,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val c = LocalG.current
    Row(
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Box(
                Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.primarySoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = c.primary, modifier = Modifier.size(17.dp))
            }
            Spacer(Modifier.width(10.dp))
        }
        Text(
            title,
            style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
            color = c.text,
            modifier = Modifier.weight(1f)
        )
        trailing?.invoke()
    }
}

@Composable
fun SoftPill(
    text: String,
    color: Color,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, null, tint = color, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    val c = LocalG.current
    Column(
        Modifier.fillMaxWidth().padding(vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(c.surfaceAlt),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = c.muted, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(12.dp))
        Text(title, style = androidx.compose.material3.MaterialTheme.typography.titleMedium, color = c.text)
        Spacer(Modifier.height(4.dp))
        Text(
            subtitle,
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            color = c.muted,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
fun MediaThumb(uri: String?, mime: String, name: String, size: Dp = 44.dp) {
    val c = LocalG.current
    val context = LocalContext.current
    val isMedia = uri != null && (mime.startsWith("image/") || mime.startsWith("video/"))
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null,
        key1 = uri
    ) {
        value = if (!isMedia || uri == null) null
        else withContext(Dispatchers.IO) { decodeThumb(context, android.net.Uri.parse(uri)) }
    }
    val shape = RoundedCornerShape(SmallRadius)
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(c.surfaceAlt),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            androidx.compose.foundation.Image(
                bitmap = bmp,
                contentDescription = name,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (mime.startsWith("video/")) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(size * 0.4f)
                    )
                }
            }
        } else {
            FileBadge(mime, name, size)
        }
    }
}

private const val THUMB_PX = 192

/** Loads a small thumbnail for an image/video content URI, never throwing. */
private fun decodeThumb(context: android.content.Context, uri: android.net.Uri): androidx.compose.ui.graphics.ImageBitmap? {
    return runCatching {
        val bmp: android.graphics.Bitmap? = if (android.os.Build.VERSION.SDK_INT >= 29) {
            runCatching {
                context.contentResolver.loadThumbnail(uri, android.util.Size(THUMB_PX, THUMB_PX), null)
            }.getOrNull()
        } else null
        val resolved = bmp ?: runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, bounds)
            }
            val opts = android.graphics.BitmapFactory.Options()
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / sample > THUMB_PX * 2) sample *= 2
            opts.inSampleSize = sample
            context.contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, opts)
            }
        }.getOrNull()
        resolved?.asImageBitmap()
    }.getOrNull()
}

@Composable
fun FileBadge(mime: String, name: String, size: Dp = 44.dp) {
    val c = LocalG.current
    val (icon, tint) = fileVisual(mime, name, c.primary, c.accent)
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(SmallRadius))
            .background(tint.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(size * 0.45f))
    }
}

fun fileVisual(
    mime: String,
    name: String,
    primary: Color,
    accent: Color
): Pair<ImageVector, Color> {
    val lower = name.lowercase()
    return when {
        mime.startsWith("image/") -> Icons.Rounded.Image to accent
        mime.startsWith("video/") -> Icons.Rounded.Movie to primary
        mime.startsWith("audio/") -> Icons.Rounded.MusicNote to Color(0xFF8B5CF6)
        mime.contains("pdf") || lower.endsWith(".pdf") -> Icons.Rounded.PictureAsPdf to Color(0xFFDC2626)
        lower.endsWith(".apk") -> Icons.Rounded.Android to Color(0xFF16A34A)
        lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z") ->
            Icons.Rounded.FolderZip to Color(0xFFE09B2D)
        mime.startsWith("text/") || lower.endsWith(".doc") || lower.endsWith(".docx") ->
            Icons.Rounded.Description to Color(0xFF2563EB)
        else -> Icons.Rounded.InsertDriveFile to Color(0xFF64748B)
    }
}

@Composable
fun RowLabel(
    label: String,
    value: String,
    valueColor: Color? = null
) {
    val c = LocalG.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = androidx.compose.material3.MaterialTheme.typography.bodyMedium, color = c.muted)
        Text(
            value,
            style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
            color = valueColor ?: c.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun DividerLine() {
    val c = LocalG.current
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
            .height(1.dp)
            .background(c.stroke)
    )
}

@Composable
fun BigActionButton(
    text: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val c = LocalG.current
    val shape = RoundedCornerShape(SmallRadius)
    Box(
        modifier
            .fillMaxWidth()
            .height(54.dp)
            .clip(shape)
            .background(if (enabled) c.primary else c.primary.copy(alpha = 0.35f))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(icon, null, tint = c.onPrimary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text,
                style = androidx.compose.material3.MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = c.onPrimary
            )
        }
    }
}

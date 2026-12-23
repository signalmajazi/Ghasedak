package ir.ghasedak.app.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowOutward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.ghasedak.app.BuildConfig
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.Direction
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.data.TransferStatus
import ir.ghasedak.app.ui.components.EmptyState
import ir.ghasedak.app.ui.components.FileBadge
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.components.SectionHeader
import ir.ghasedak.app.ui.components.SoftPill
import ir.ghasedak.app.ui.theme.LocalG
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun HomeScreen(
    core: Core,
    onSend: () -> Unit,
    onScan: () -> Unit,
    onShowQr: () -> Unit,
    onTransfers: () -> Unit,
    onSettings: () -> Unit,
    onPeers: () -> Unit
) {
    val c = LocalG.current
    val peers by core.peers.collectAsStateWithLifecycle()
    val transfers by core.transfers.collectAsStateWithLifecycle()
    val state by core.state.collectAsStateWithLifecycle()
    val sessions by core.activeSessions.collectAsStateWithLifecycle()
    val linked by core.connectedPeers.collectAsStateWithLifecycle()
    val linkMethods by core.linkMethods.collectAsStateWithLifecycle()
    val connectedIds = (sessions.keys + linked.keys).toSet()

    val incoming = transfers.filter { it.direction == Direction.IN && it.status == TransferStatus.ACTIVE }
    val outgoing = transfers.filter { it.direction == Direction.OUT && it.status == TransferStatus.ACTIVE }
    val active = incoming + outgoing
    val totalBytes = active.sumOf { it.size }
    val doneBytes = active.sumOf { it.bytesDone }
    val speed = active.sumOf { it.speed }
    val progress = if (totalBytes <= 0) 0f else (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
    val recent = transfers.filter { it.isFinished }.take(3)

    Column(Modifier.fillMaxSize()) {
        // Fixed header: stays in place while the list scrolls.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "قاصدک",
                    style = MaterialTheme.typography.headlineMedium,
                    color = c.text
                )
                Text(
                    Fmt.fa(state.settings.deviceName.ifBlank { "دستگاه من" }),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted
                )
            }
            IconButton(onClick = onShowQr) {
                Icon(Icons.Rounded.QrCodeScanner, "بارکد من", tint = c.primary)
            }
            IconButton(onClick = onSettings) {
                Icon(Icons.Rounded.Settings, "تنظیمات", tint = c.muted)
            }
        }

        // Always-visible connection banner: which device we are linked with
        // and over which transport, or that this phone is ready to be joined.
        val wdState by core.wifiDirect.state.collectAsStateWithLifecycle()
        val hsState by core.hotspot.state.collectAsStateWithLifecycle()
        val code by core.pairingCode.collectAsStateWithLifecycle()
        val connectedNow = peers.values.filter { connectedIds.contains(it.id) }
        val readyHint = when {
            connectedNow.isNotEmpty() -> ""
            wdState.groupFormed && wdState.groupOwner ->
                "آمادهٔ اتصال با وای‌فای دایرکت · کد: " + Fmt.ltr(code)
            hsState.active -> "آمادهٔ اتصال با هات‌اسپات · کد: " + Fmt.ltr(code)
            else -> ""
        }
        if (connectedNow.isNotEmpty() || readyHint.isNotEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                connectedNow.take(2).forEach { peer ->
                    val method = linkMethods[peer.id].orEmpty()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(c.success.copy(alpha = 0.12f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(9.dp).clip(CircleShape).background(c.success)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            Fmt.ltr(peer.name),
                            style = MaterialTheme.typography.labelLarge,
                            color = c.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        SoftPill(
                            text = "متصل · " + linkMethodLabel(method),
                            color = c.success
                        )
                    }
                }
                if (connectedNow.isEmpty() && readyHint.isNotEmpty()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(c.primarySoft)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(9.dp).clip(CircleShape).background(c.primary))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            Fmt.fa(readyHint),
                            style = MaterialTheme.typography.labelMedium,
                            color = c.primary,
                            maxLines = 2,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 4.dp, bottom = 16.dp)
        ) {
            item {
                Spacer(Modifier.height(8.dp))
                Box(
                Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                ReceiveRing(
                    progress = progress,
                    speed = if (active.isEmpty()) null else Fmt.speed(speed),
                    active = active.isNotEmpty(),
                    onClick = onShowQr
                )
            }
            Spacer(Modifier.height(10.dp))
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    if (active.isEmpty()) "آمادهٔ دریافت" else "در حال انتقال",
                    style = MaterialTheme.typography.titleLarge,
                    color = c.text
                )
                Spacer(Modifier.height(2.dp))
                val connectedNames = peers.values
                    .filter { connectedIds.contains(it.id) }
                    .map { it.name }
                Text(
                    if (connectedIds.isEmpty()) "به دستگاهی وصل نیستی"
                    else Fmt.fa("${connectedIds.size} دستگاه متصل") +
                        connectedNames.firstOrNull()?.let { " · " + Fmt.ltr(it) }.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (connectedIds.isEmpty()) c.muted else c.success
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionTile(
                    title = "ارسال",
                    subtitle = "فایل و پوشه",
                    icon = Icons.Rounded.Upload,
                    tint = c.primary,
                    modifier = Modifier.weight(1f),
                    onClick = onSend
                )
                ActionTile(
                    title = "اسکن بارکد",
                    subtitle = "اتصال فوری",
                    icon = Icons.Rounded.QrCodeScanner,
                    tint = c.accent,
                    modifier = Modifier.weight(1f),
                    onClick = onScan
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard(padding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(c.primarySoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Bolt, null, tint = c.primary, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("اتصال هوشمند", style = MaterialTheme.typography.titleMedium, color = c.text)
                        Text(
                            "انتقال مستقیم روی وای‌فای، بدون اینترنت",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted
                        )
                    }
                    SoftPill(
                        text = if (state.settings.privateMode) "مخفی" else "فعال",
                        color = if (state.settings.privateMode) c.warn else c.success
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            SectionHeader(
                title = "دستگاه‌های نزدیک",
                icon = Icons.Rounded.Devices,
                trailing = {
                    if (peers.isNotEmpty()) {
                        Text(
                            Fmt.fa("${peers.size}"),
                            style = MaterialTheme.typography.labelMedium,
                            color = c.muted
                        )
                    }
                }
            )
        }

        if (peers.isEmpty()) {
            item {
                GCard(padding = 6.dp) {
                    EmptyState(
                        icon = Icons.Rounded.Devices,
                        title = "دستگاهی پیدا نشد",
                        subtitle = "روی هر دو گوشی وای‌فای روشن باشد، یا با اسکن بارکد مستقیم وصل شوید."
                    )
                }
            }
        } else {
            items(peers.values.toList(), key = { it.id }) { peer ->
                PeerRow(
                    peer = peer,
                    connected = connectedIds.contains(peer.id),
                    method = linkMethods[peer.id].orEmpty(),
                    onClick = onSend
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        item {
            Spacer(Modifier.height(6.dp))
            SectionHeader(
                title = "آخرین انتقال‌ها",
                icon = Icons.Rounded.ArrowOutward,
                trailing = {
                    Text(
                        "همه",
                        style = MaterialTheme.typography.labelLarge,
                        color = c.primary,
                        modifier = Modifier.clickable { onTransfers() }.padding(6.dp)
                    )
                }
            )
        }

        if (recent.isEmpty()) {
            item {
                GCard(padding = 6.dp) {
                    EmptyState(
                        icon = Icons.Rounded.Download,
                        title = "هنوز انتقالی نبوده",
                        subtitle = "اولین فایل را بفرست تا اینجا ببینی."
                    )
                }
            }
        } else {
            items(recent, key = { it.id }) { item ->
                GCard(padding = 12.dp, onClick = onTransfers) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FileBadge(item.mime, item.fileName)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.fileName,
                                style = MaterialTheme.typography.titleSmall,
                                color = c.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                Fmt.fa("${Fmt.size(item.size)} · ${Fmt.timeAgo(item.createdAt)}"),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.muted
                            )
                        }
                        Icon(
                            if (item.direction == Direction.IN) Icons.Rounded.Download else Icons.Rounded.Upload,
                            null,
                            tint = if (item.status == TransferStatus.DONE) c.success else c.error,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }
    }
}

@Composable
private fun ActionTile(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val c = LocalG.current
    GCard(modifier = modifier, padding = 14.dp, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(tint.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, color = c.text)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = c.muted)
            }
        }
    }
}

@Composable
private fun PeerRow(peer: PeerDevice, connected: Boolean, method: String = "", onClick: () -> Unit) {
    val c = LocalG.current
    val newer = peer.versionCode > BuildConfig.VERSION_CODE
    val older = peer.versionCode in 1 until BuildConfig.VERSION_CODE
    GCard(padding = 12.dp, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(42.dp).clip(CircleShape).background(c.primarySoft),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    peer.name.take(1),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = c.primary
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    Fmt.ltr(peer.name),
                    style = MaterialTheme.typography.titleSmall,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    run {
                        val base = Fmt.ltr(peer.ip) + if (peer.trusted) " · مورد اعتماد" else ""
                        if (connected && method.isNotBlank()) base + " · " + linkMethodLabel(method)
                        else base
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            when {
                older -> SoftPill(text = "بروزرسانی کنید", color = c.warn)
                newer -> SoftPill(text = "نسخهٔ جدید", color = c.warn)
                else -> SoftPill(
                    text = if (connected) "متصل" else "نزدیک",
                    color = if (connected) c.success else c.muted
                )
            }
            Icon(Icons.Rounded.ChevronLeft, null, tint = c.muted, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
fun ReceiveRing(
    progress: Float,
    speed: String?,
    active: Boolean,
    onClick: () -> Unit
) {
    val c = LocalG.current
    val transition = rememberInfiniteTransition(label = "ring")
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (active) 2200 else 9000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "spin"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.97f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    Box(
        Modifier.size(268.dp).clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val outer = size.minDimension / 2f - 6f
            val ringStroke = Stroke(width = 6f, cap = StrokeCap.Round)

            drawCircle(color = c.ring.copy(alpha = 0.55f), radius = outer, center = center, style = ringStroke)

            val ticks = 60
            for (i in 0 until ticks) {
                val angle = (i.toFloat() / ticks) * 2 * PI
                val inner = outer - 10f
                val outerTick = outer - 4f
                val x1 = center.x + (inner * cos(angle)).toFloat()
                val y1 = center.y + (inner * sin(angle)).toFloat()
                val x2 = center.x + (outerTick * cos(angle)).toFloat()
                val y2 = center.y + (outerTick * sin(angle)).toFloat()
                drawLine(
                    color = c.ring.copy(alpha = if (i % 5 == 0) 0.9f else 0.35f),
                    start = Offset(x1, y1),
                    end = Offset(x2, y2),
                    strokeWidth = if (i % 5 == 0) 2.4f else 1.2f
                )
            }

            rotate(spin, center) {
                val arcSize = Size(outer * 2, outer * 2)
                val topLeft = Offset(center.x - outer, center.y - outer)
                drawArc(
                    brush = Brush.sweepGradient(listOf(c.primary, c.accent, c.primary)),
                    startAngle = 0f,
                    sweepAngle = 78f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = ringStroke
                )
                drawArc(
                    color = c.accent.copy(alpha = 0.65f),
                    startAngle = 190f,
                    sweepAngle = 40f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = ringStroke
                )
            }

            if (active) {
                drawArc(
                    color = c.primary,
                    startAngle = -90f,
                    sweepAngle = 360f * progress,
                    useCenter = false,
                    topLeft = Offset(center.x - outer + 14f, center.y - outer + 14f),
                    size = Size((outer - 14f) * 2, (outer - 14f) * 2),
                    style = Stroke(width = 7f, cap = StrokeCap.Round)
                )
            }
        }

        Box(
            Modifier
                .size((if (active) 168.dp else 158.dp) * (if (active) 1f else pulse))
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(c.surface, c.primarySoft.copy(alpha = 0.75f))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Rounded.Download,
                    null,
                    tint = c.primary,
                    modifier = Modifier.size(38.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (active) Fmt.percent((progress * 100).toLong(), 100) else "دریافت",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = if (active) 26.sp else 19.sp
                    ),
                    color = c.text,
                    textAlign = TextAlign.Center
                )
                if (speed != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(speed, style = MaterialTheme.typography.labelMedium, color = c.primary)
                } else {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "بارکد را نشان بده",
                        style = MaterialTheme.typography.labelSmall,
                        color = c.muted
                    )
                }
            }
        }
    }
}

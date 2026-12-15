package ir.ghasedak.app.ui.screens

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.core.Qr
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.theme.LocalG

@Composable
fun QrScreen(core: Core, onBack: () -> Unit) {
    val c = LocalG.current
    val state by core.state.collectAsStateWithLifecycle()
    val token by core.token.collectAsStateWithLifecycle()
    val code by core.pairingCode.collectAsStateWithLifecycle()
    var nonce by remember { mutableStateOf(0) }

    // A fresh token each time the screen opens: a photographed QR stops
    // working once it ages out instead of granting permanent access.
    LaunchedEffect(Unit) { core.rotateToken() }

    val payloadText = remember(token, nonce, state.settings.deviceName, state.settings.privateMode) {
        core.json.encodeToString(
            ir.ghasedak.app.core.QrPayload.serializer(),
            core.qrPayload()
        )
    }
    val bitmap = remember(payloadText) {
        Qr.encode(payloadText, 720)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "بازگشت", tint = c.text) }
            Text("بارکد من", style = MaterialTheme.typography.headlineSmall, color = c.text)
        }

        Column(
            Modifier.fillMaxSize().padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            GCard(padding = 22.dp) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "بارکد اتصال",
                        modifier = Modifier.size(230.dp).clip(RoundedCornerShape(16.dp))
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    Fmt.fa(state.settings.deviceName.ifBlank { "دستگاه من" }),
                    style = MaterialTheme.typography.titleLarge,
                    color = c.text,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "این بارکد را دستگاه مقابل اسکن کند",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }

            Spacer(Modifier.height(14.dp))

            GCard(padding = 18.dp) {
                Text(
                    "کد عددی",
                    style = MaterialTheme.typography.labelLarge,
                    color = c.muted,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    Fmt.fa(code.chunked(3).joinToString(" ")),
                    style = MaterialTheme.typography.displayMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 34.sp
                    ),
                    color = c.primary,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    Fmt.fa("${core.qrPayload().ip}:${core.port}"),
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceAlt)
                        .clickable { core.rotateToken(); nonce++ }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Refresh, null, tint = c.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(
                            "کد جدید",
                            style = MaterialTheme.typography.labelLarge,
                            color = c.text,
                            modifier = Modifier.padding(2.dp)
                        )
                    }
                }
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceAlt)
                        .clickable {
                            val context = core.context
                            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(
                                    android.content.Intent.EXTRA_TEXT,
                                    "قاصدک · ${state.settings.deviceName}\nکد اتصال: $code"
                                )
                            }
                            runCatching {
                                context.startActivity(
                                    android.content.Intent.createChooser(send, "اشتراک کد")
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Share, null, tint = c.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("اشتراک", style = MaterialTheme.typography.labelLarge, color = c.text)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { core.rotateToken(); nonce++ }) {
                Text("ساختن کد تازه")
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "اتصال فقط روی شبکهٔ محلی انجام می‌شود و رمزنگاری‌شده است.",
                style = MaterialTheme.typography.labelSmall,
                color = c.muted,
                textAlign = TextAlign.Center
            )
        }
    }
}

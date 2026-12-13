package app.gallerysync.ui

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gallerysync.FolderStat
import app.gallerysync.LiveState
import app.gallerysync.MainViewModel
import app.gallerysync.Summary
import coil.compose.AsyncImage

@Composable
fun HomeScreen(vm: MainViewModel, onOpenSettings: () -> Unit) {
    val summary by vm.summary.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val ctx = LocalContext.current

    LazyColumn(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(
            start = 20.dp, end = 20.dp,
            top = insets.calculateTopPadding() + 8.dp,
            bottom = 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Gallery Sync", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Telegram → ${vm.prefs.chatTitle}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { vm.openGallery { ctx.startActivity(it) } }) { Text("খুলুন") }
            }
        }
        item { StatusCard(vm, summary, live) }
        if (vm.lastError.isNotBlank() && !live.running) {
            item { ErrorBanner(vm.lastError, onRetry = { vm.syncNow() }) }
        }
        item { StatsRow(summary) }
        item {
            Row(Modifier.padding(top = 8.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("ফোল্ডার", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                Text("${folders.size}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (folders.isEmpty()) {
            item {
                Text(
                    "ফোল্ডার খোঁজা হচ্ছে…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(4.dp)
                )
            }
        }
        items(folders, key = { it.folder.bucketId }) { f ->
            FolderRow(f, active = live.running && live.folderName == f.folder.name) { vm.setFolderEnabled(f.folder.bucketId, it) }
        }
    }
}

@Composable
private fun StatusCard(vm: MainViewModel, s: Summary, live: LiveState) {
    val on = MaterialTheme.colorScheme.onPrimary
    val target = s.target
    val fraction = if (target > 0) s.done.toFloat() / target else 0f
    val animated by animateFloatAsState(fraction, label = "overall")
    val allDone = target > 0 && s.pending == 0 && s.failed == 0

    val (title, sub) = when {
        vm.paused -> "ব্যাকআপ বন্ধ আছে" to "চালু করলে আবার শুরু হবে"
        live.waitingSec > 0 -> "একটু বিরতি" to "Telegram ${live.waitingSec} সেকেন্ড অপেক্ষা করতে বলেছে"
        live.running && live.fileName != null -> "আপলোড হচ্ছে" to "${live.folderName} · ${live.fileName}"
        live.running -> "খোঁজা হচ্ছে" to live.phase
        allDone -> "সব ব্যাকআপ হয়ে গেছে" to lastSyncText(vm.prefs.lastSyncAt)
        target == 0 -> "প্রস্তুত" to "ছবি খোঁজা হচ্ছে…"
        else -> "${s.pending}টি বাকি আছে" to waitingReason(vm)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.primary)
            .padding(20.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(92.dp)) {
                CircularProgressIndicator(
                    progress = { 1f },
                    modifier = Modifier.fillMaxSize(),
                    color = on.copy(alpha = 0.18f),
                    strokeWidth = 9.dp,
                    trackColor = Color.Transparent,
                )
                CircularProgressIndicator(
                    progress = { animated },
                    modifier = Modifier.fillMaxSize(),
                    color = on,
                    strokeWidth = 9.dp,
                    strokeCap = StrokeCap.Round,
                    trackColor = Color.Transparent,
                )
                if (allDone) Icon(Icons.Rounded.CheckCircle, null, tint = on, modifier = Modifier.size(36.dp))
                else Text("${(fraction * 100).toInt()}%", color = on, fontWeight = FontWeight.Bold, fontSize = 22.sp)
            }
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = on, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    sub, color = on.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "${s.done} / $target ফাইল",
                    color = on.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
        AnimatedVisibility(live.running && live.fileName != null) {
            LinearProgressIndicator(
                progress = { live.progress },
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp).height(6.dp).clip(CircleShape),
                color = on,
                trackColor = on.copy(alpha = 0.2f),
                drawStopIndicator = {},
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { vm.syncNow() },
                enabled = !vm.paused && !live.running,
                shape = RoundedCornerShape(14.dp),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                    containerColor = on, contentColor = MaterialTheme.colorScheme.primary,
                    disabledContainerColor = on.copy(alpha = 0.25f), disabledContentColor = on.copy(alpha = 0.7f)
                ),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text(if (live.running) "চলছে…" else "এখনই সিঙ্ক")
            }
            FilledTonalButton(
                onClick = { vm.togglePause() },
                shape = RoundedCornerShape(14.dp),
                colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                    containerColor = on.copy(alpha = 0.18f), contentColor = on
                ),
                modifier = Modifier.weight(1f)
            ) {
                Icon(if (vm.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (vm.paused) "চালু করুন" else "থামান")
            }
        }
    }
}

private fun waitingReason(vm: MainViewModel): String = when {
    !vm.lastError.isNullOrBlank() -> "একটা সমস্যায় থেমে আছে — নিচে দেখুন"
    vm.prefs.wifiOnly && vm.prefs.chargingOnly -> "Wi-Fi আর চার্জিং-এর অপেক্ষায়"
    vm.prefs.wifiOnly -> "Wi-Fi পেলেই আপলোড শুরু হবে"
    vm.prefs.chargingOnly -> "চার্জে দিলে আপলোড শুরু হবে"
    else -> "ইন্টারনেট পেলেই আপলোড শুরু হবে"
}

private fun lastSyncText(at: Long): String =
    if (at == 0L) "নতুন ছবি এলেই আপলোড হবে"
    else "শেষ সিঙ্ক " + DateUtils.getRelativeTimeSpanString(at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)

@Composable
private fun ErrorBanner(text: String, onRetry: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.errorContainer).padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
        Spacer(Modifier.width(12.dp))
        Text(text, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry) { Text("আবার চেষ্টা") }
    }
}

@Composable
private fun StatsRow(s: Summary) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Stat(Modifier.weight(1f), "${s.done}", "আপলোড হয়েছে", Success)
        Stat(Modifier.weight(1f), "${s.pending}", "বাকি", MaterialTheme.colorScheme.primary)
        Stat(
            Modifier.weight(1f), "${s.tooLarge + s.failed}", "বাদ পড়েছে",
            if (s.tooLarge + s.failed > 0) Warning else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun Stat(modifier: Modifier, value: String, label: String, accent: Color) {
    Column(
        modifier.clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = accent)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun FolderRow(f: FolderStat, active: Boolean, onToggle: (Boolean) -> Unit) {
    val target = f.done + f.pending + f.failed
    val p = if (target > 0) f.done.toFloat() / target else 1f
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(
                if (active) 2.dp else 1.dp,
                if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                RoundedCornerShape(20.dp)
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Folder, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            if (f.cover != null) {
                AsyncImage(
                    model = f.cover, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                f.folder.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            val detail = when {
                !f.folder.enabled -> "বন্ধ · ${f.total}টি ফাইল"
                target == 0 && f.ignored > 0 -> "নতুন ছবির অপেক্ষায়"
                f.pending == 0 && f.failed == 0 -> "${f.done}টি · সব আপলোড হয়েছে"
                else -> "${f.done} / $target আপলোড হয়েছে"
            }
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (f.folder.enabled && target > 0) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { p },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                    color = if (p >= 1f) Success else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    drawStopIndicator = {},
                )
            }
            if (f.tooLarge > 0 && f.folder.enabled) {
                Text(
                    "${f.tooLarge}টি ফাইল ২ GB-এর বড়, Telegram নেয় না",
                    style = MaterialTheme.typography.labelSmall, color = Warning,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        if (active) Icon(Icons.Rounded.CloudUpload, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 4.dp))
        Switch(checked = f.folder.enabled, onCheckedChange = onToggle)
    }
}

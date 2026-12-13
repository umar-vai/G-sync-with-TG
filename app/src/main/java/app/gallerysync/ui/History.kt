package app.gallerysync.ui

import android.accounts.AccountManager
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gallerysync.AccountRecord
import app.gallerysync.AppRecord
import app.gallerysync.DeviceInfo
import app.gallerysync.MainViewModel
import coil.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val dateFmt = SimpleDateFormat("d MMM yyyy", Locale.ENGLISH)
private fun day(t: Long) = dateFmt.format(Date(t))

@Composable
private fun ScreenHeader(title: String, sub: String) {
    Column(Modifier.padding(bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
    ) { content() }
}

@Composable
private fun Badge(text: String, color: Color) {
    Text(
        text,
        color = color,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(CircleShape).background(color.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

// ===================== Gmail =====================

@Composable
fun AccountsScreen(vm: MainViewModel) {
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            vm.accountChosen(
                r.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME),
                r.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE),
            )
        }
    }
    val current = accounts.filter { it.removedAt == null }
    val removed = accounts.filter { it.removedAt != null }

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ScreenHeader("জিমেইল হিস্টোরি", "এই ফোনে কোন কোন জিমেইল ছিল — Telegram-এর \"📧 জিমেইল\" Topic-এও জমা থাকে") }
        item {
            Button(
                onClick = { runCatching { picker.launch(DeviceInfo.chooseAccountIntent()) } },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Icon(Icons.Rounded.Add, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                Text("জিমেইল যোগ করুন")
            }
        }
        item {
            Text(
                "Android নিরাপত্তার জন্য অ্যাপকে শুধু সেই অ্যাকাউন্টগুলো দেখায় যেগুলো আপনি নিজে বেছে দেন। তাই ফোনের প্রতিটা জিমেইল একবার করে উপরের বাটন দিয়ে বেছে দিন। এরপর থেকে কোনোটা ফোন থেকে সরে গেলে অ্যাপ নিজেই তারিখসহ লিখে রাখবে।",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (accounts.isEmpty()) {
            item { EmptyNote(Icons.Rounded.Email, "এখনো কোনো জিমেইল যোগ করা হয়নি") }
        }
        if (current.isNotEmpty()) {
            item { SectionLabel("এখন ফোনে আছে (${current.size})") }
            items(current, key = { "c" + it.name }) { AccountRow(it) }
        }
        if (removed.isNotEmpty()) {
            item { SectionLabel("আগে ছিল (${removed.size})") }
            items(removed, key = { "r" + it.name }) { AccountRow(it) }
        }
    }
}

@Composable
private fun AccountRow(a: AccountRecord) {
    Card {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    a.name.take(1).uppercase(),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(a.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (a.removedAt == null) "প্রথম দেখা ${day(a.firstSeen)}"
                    else "${day(a.firstSeen)} থেকে ${day(a.removedAt)} পর্যন্ত ছিল",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            if (a.removedAt == null) Badge("আছে", Success) else Badge("সরানো", MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ===================== Apps =====================

private enum class AppFilter(val label: String) { MINE("আমার অ্যাপ"), ALL("সব"), REMOVED("মুছে ফেলা") }

@Composable
fun AppsScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val apps by vm.apps.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(AppFilter.MINE) }
    var query by rememberSaveable { mutableStateOf("") }

    val shown = remember(apps, filter, query, vm.usageAccess) {
        apps.asSequence()
            .filter {
                when (filter) {
                    AppFilter.MINE -> it.removedAt == null && !it.isSystem
                    AppFilter.ALL -> it.removedAt == null
                    AppFilter.REMOVED -> it.removedAt != null
                }
            }
            .filter { query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true) }
            .sortedWith(
                if (vm.usageAccess && filter != AppFilter.REMOVED) compareByDescending<AppRecord> { it.lastUsed }.thenBy { it.label.lowercase() }
                else compareBy { it.label.lowercase() }
            )
            .toList()
    }

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            ScreenHeader(
                "অ্যাপ লিস্ট",
                "${apps.count { it.removedAt == null && !it.isSystem }}টি অ্যাপ ইনস্টল করা — Play Store লিংকসহ Telegram-এর \"📱 অ্যাপ লিস্ট\" Topic-এ জমা থাকে"
            )
        }
        if (!vm.usageAccess) {
            item {
                Card {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Insights, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("কোন অ্যাপ কতক্ষণ চালান দেখুন", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(
                                "\"Usage access\" চালু করলে শেষ কবে চালিয়েছেন আর ৭ দিনে কত সময় — সেটাও দেখাবে",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = {
                            runCatching {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                                )
                            }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } }
                        }) { Text("চালু করুন") }
                    }
                }
            }
        }
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("অ্যাপ খুঁজুন") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppFilter.entries.forEach { f ->
                    FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.label) })
                }
            }
        }
        if (shown.isEmpty()) {
            item { EmptyNote(Icons.Rounded.Apps, if (filter == AppFilter.REMOVED) "এখনো কোনো অ্যাপ মুছে ফেলা হয়নি" else "কোনো অ্যাপ পাওয়া যায়নি") }
        }
        items(shown, key = { it.pkg }) { AppRow(it, vm.usageAccess) }
    }
}

@Composable
private fun AppRow(a: AppRecord, usage: Boolean) {
    val ctx = LocalContext.current
    Card(Modifier.clickable {
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${a.pkg}")))
        }
    }) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Apps, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                if (a.removedAt == null && a.iconRes != 0) {
                    AsyncImage(
                        model = Uri.parse("android.resource://${a.pkg}/${a.iconRes}"),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(a.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val line = when {
                    a.removedAt != null -> "মুছে ফেলা হয়েছে ${day(a.removedAt)}"
                    usage && a.lastUsed > 0 -> "শেষ ব্যবহার " + DateUtils.getRelativeTimeSpanString(a.lastUsed, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS) +
                        (if (a.usage7d > 60_000) " · ৭ দিনে ${duration(a.usage7d)}" else "")
                    else -> "ইনস্টল ${day(a.installedAt)}"
                }
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (a.isSystem) {
                Spacer(Modifier.width(8.dp))
                Badge("সিস্টেম", MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun duration(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60} ঘণ্টা ${m % 60} মি." else "$m মি."
}

@Composable
private fun EmptyNote(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(8.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

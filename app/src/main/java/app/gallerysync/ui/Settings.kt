package app.gallerysync.ui

import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.gallerysync.canInstallUpdates
import kotlinx.coroutines.launch

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Notes
import androidx.compose.material.icons.rounded.Power
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.gallerysync.MainViewModel
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance

@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val ctx = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val v = vm.settingsVersion // recompose when settings change
    val p = vm.prefs
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val battery = remember(tick) { vm.isIgnoringBattery() }
    var confirmLogout by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val update by app.gallerysync.Updater.state.collectAsStateWithLifecycle()

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding()
    ) {
        Text(
            "সেটিংস", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 4.dp)
        )
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            SectionLabel("দেখতে কেমন")
            Group { AppearancePicker(vm) }

            Spacer(Modifier.height(20.dp))
            SectionLabel("আপলোড")
            Group {
                SwitchItem(Icons.Rounded.Wifi, "শুধু Wi-Fi-তে", "মোবাইল ডাটা খরচ হবে না", p.wifiOnly) {
                    vm.updateSetting({ wifiOnly = it }, reschedule = true)
                }
                Divider()
                SwitchItem(Icons.Rounded.Power, "শুধু চার্জে থাকলে", "ব্যাটারি বাঁচাতে", p.chargingOnly) {
                    vm.updateSetting({ chargingOnly = it }, reschedule = true)
                }
                Divider()
                SwitchItem(Icons.Rounded.HighQuality, "অরিজিনাল কোয়ালিটি", "ফাইল হিসেবে পাঠাবে, কোনো কমপ্রেশন নেই", p.originalQuality) {
                    vm.updateSetting({ originalQuality = it })
                }
                Divider()
                SwitchItem(Icons.Rounded.Videocam, "ভিডিও আপলোড", "ভিডিওগুলোও ব্যাকআপ হবে (২ GB পর্যন্ত)", p.includeVideos) {
                    vm.updateSetting({ includeVideos = it }, reschedule = true)
                }
                Divider()
                SwitchItem(Icons.Rounded.Notes, "নাম ও তারিখ লিখুন", "প্রতিটা ছবির নিচে ফাইলের নাম আর তারিখ", p.addCaption) {
                    vm.updateSetting({ addCaption = it })
                }
                Divider()
                SwitchItem(Icons.Rounded.Apps, "অ্যাপ ও জিমেইলের তালিকা", "Telegram-এ আলাদা Topic-এ জমা রাখবে", p.backupDeviceInfo) {
                    vm.updateSetting({ backupDeviceInfo = it })
                }
                Divider()
                SwitchItem(Icons.Rounded.CreateNewFolder, "নতুন ফোল্ডার নিজে থেকে চালু", "নতুন ফোল্ডার পেলেই তার সেকশন খুলে আপলোড শুরু", p.newFoldersEnabled) {
                    vm.updateSetting({ newFoldersEnabled = it })
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionLabel("ফাইল")
            Group {
                if (!p.backupExisting) {
                    ActionItem(Icons.Rounded.History, "পুরোনো ছবিগুলোও আপলোড করুন", "সেটআপের আগের ছবি ও ভিডিও যোগ হবে") {
                        vm.includeOldMedia()
                    }
                    Divider()
                }
                ActionItem(Icons.Rounded.Refresh, "ব্যর্থ ফাইল আবার চেষ্টা করুন", "যেগুলো আপলোড হয়নি সেগুলো আবার পাঠাবে") {
                    vm.retryFailed()
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionLabel("ফোন")
            Group {
                ActionItem(
                    Icons.Rounded.BatteryChargingFull, "ব্যাকগ্রাউন্ডে চলতে দিন",
                    if (battery) "চালু আছে ✓" else "বন্ধ — ফোন মাঝে মাঝে ব্যাকআপ থামিয়ে দিতে পারে",
                    enabled = !battery
                ) {
                    runCatching {
                        ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionLabel("জায়গা")
            Group {
                ActionItem(
                    Icons.Rounded.CleaningServices, "গ্যালারির ক্যাশ খালি করুন",
                    "গ্যালারিতে দেখা ছবির কপি মুছবে। Telegram-এ রাখা ছবি থাকবে"
                ) {
                    scope.launch {
                        app.gallerysync.CloudGallery.trimCache(0)
                        android.widget.Toast.makeText(ctx, "ক্যাশ খালি করা হলো", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }

            if (app.gallerysync.Updater.enabled) {
                Spacer(Modifier.height(20.dp))
                SectionLabel("আপডেট")
                Group {
                    val (title, sub) = when (val u = update) {
                        app.gallerysync.Updater.State.Checking -> "খোঁজা হচ্ছে…" to "GitHub-এ নতুন ভার্সন দেখা হচ্ছে"
                        app.gallerysync.Updater.State.UpToDate -> "সর্বশেষ ভার্সন আছে ✓" to "ভার্সন ${app.gallerysync.BuildConfig.VERSION_NAME}"
                        is app.gallerysync.Updater.State.Available -> "নতুন ভার্সন ${u.release.version}" to "চাপ দিলে নামিয়ে ইনস্টল হবে"
                        is app.gallerysync.Updater.State.Downloading -> "নামানো হচ্ছে ${(u.progress * 100).toInt()}%" to "ভার্সন ${u.release.version}"
                        is app.gallerysync.Updater.State.Installing -> "ইনস্টল হচ্ছে…" to "Android জিজ্ঞেস করলে 'আপডেট' চাপুন"
                        is app.gallerysync.Updater.State.Failed -> "আবার চেষ্টা করুন" to u.message
                        else -> "আপডেট খুঁজুন" to "ভার্সন ${app.gallerysync.BuildConfig.VERSION_NAME} · নতুন এলে নিজে থেকেই আসবে"
                    }
                    val busy = update is app.gallerysync.Updater.State.Checking ||
                        update is app.gallerysync.Updater.State.Downloading ||
                        update is app.gallerysync.Updater.State.Installing
                    ActionItem(Icons.Rounded.SystemUpdate, title, sub, enabled = !busy) {
                        if (!ctx.canInstallUpdates()) {
                            // Android needs a one-time OK before an app can install its own updates.
                            runCatching {
                                ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
                            }
                        } else scope.launch { app.gallerysync.Updater.checkAndInstall(ctx, userAsked = true) }
                    }
                    if (!ctx.canInstallUpdates()) {
                        Text(
                            "নিজে থেকে আপডেটের জন্য একবার 'এই উৎস থেকে অনুমতি দিন' চালু করতে হবে",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 56.dp, end = 16.dp, bottom = 12.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionLabel("Telegram")
            Group {
                InfoItem("অ্যাকাউন্ট", p.accountName.ifBlank { "—" })
                Divider()
                InfoItem("নম্বর", if (p.accountPhone.isNotBlank()) "+${p.accountPhone}" else "—")
                Divider()
                InfoItem("গ্রুপ", p.chatTitle)
                Divider()
                ActionItem(Icons.AutoMirrored.Rounded.Logout, "লগ আউট", "এই ফোন থেকে Telegram লগ আউট করে আবার সেটআপ", danger = true) {
                    confirmLogout = true
                }
            }
            Spacer(Modifier.height(24.dp))
            Text(
                "ছবি আর ভিডিও আপনার ফোন থেকে সরাসরি আপনার Telegram অ্যাকাউন্টে যায়, মাঝখানে অন্য কোনো সার্ভার নেই। ২ GB-এর বড় ফাইল (Premium থাকলে ৪ GB) Telegram নেয় না।",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("লগ আউট করবেন?") },
            text = { Text("ব্যাকআপ বন্ধ হবে আর অ্যাপের হিসাব মুছে যাবে। Telegram-এ যা আপলোড হয়েছে সেগুলো Gallery-তেই থাকবে।") },
            confirmButton = {
                TextButton(onClick = { confirmLogout = false; vm.logOut() }) {
                    Text("লগ আউট", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("না") } }
        )
    }
}

@Composable
private fun Group(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
    ) { content() }
}

@Composable
private fun Divider() = HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun SwitchItem(icon: ImageVector, title: String, text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    var state by remember(checked) { mutableStateOf(checked) }
    Row(
        Modifier.fillMaxWidth().clickable { state = !state; onChange(state) }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = state, onCheckedChange = { state = it; onChange(it) })
    }
}

@Composable
private fun ActionItem(
    icon: ImageVector, title: String, text: String,
    danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit,
) {
    val tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = if (danger) tint else Color.Unspecified)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun InfoItem(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(start = 56.dp, end = 16.dp, top = 14.dp, bottom = 14.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AppearancePicker(vm: MainViewModel) {
    Column(Modifier.padding(16.dp)) {
        Text("থিম", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(10.dp))
        ThemeMode.entries.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { m -> ModeChip(m, vm.themeMode == m, Modifier.weight(1f)) { vm.chooseTheme(m) } }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text("রং", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(10.dp))
        val accents = Accent.entries.filter { it != Accent.DYNAMIC || Build.VERSION.SDK_INT >= 31 }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            accents.forEach { a -> AccentDot(a, vm.accent == a) { vm.chooseAccent(a) } }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "বেছে নেওয়া রং: ${vm.accent.label}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ModeChip(mode: ThemeMode, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val (bg, fg) = when (mode) {
        ThemeMode.SYSTEM -> cs.surfaceContainerHigh to cs.onSurface
        ThemeMode.LIGHT -> Color(0xFFF6F7FB) to Color(0xFF12152A)
        ThemeMode.DARK -> Color(0xFF181B2C) to Color(0xFFECEEF7)
        ThemeMode.BLACK -> Color.Black to Color(0xFFECEEF7)
    }
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (selected) 2.dp else 1.dp, if (selected) cs.primary else cs.outlineVariant, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (selected) {
            Icon(Icons.Rounded.Check, null, tint = fg, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(mode.label, color = fg, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun AccentDot(a: Accent, selected: Boolean, onClick: () -> Unit) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val c = if (dark) a.dark else a.light
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .border(if (selected) 3.dp else 0.dp, if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
            .padding(if (selected) 5.dp else 0.dp)
            .clip(CircleShape)
            .background(
                if (a == Accent.DYNAMIC) Brush.sweepGradient(listOf(Color(0xFF1E5BFF), Color(0xFF16A34A), Color(0xFFF59E0B), Color(0xFFBE185D), Color(0xFF1E5BFF)))
                else Brush.linearGradient(listOf(c, c))
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (selected) Icon(Icons.Rounded.Check, a.label, tint = if (dark) Color(0xFF0B0F1F) else Color.White, modifier = Modifier.size(18.dp))
    }
}

package app.gallerysync.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Topic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.gallerysync.Auth
import app.gallerysync.MainViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import app.gallerysync.Permissions

private const val STEPS = 5

@Composable
fun SetupScreen(vm: MainViewModel) {
    BackHandler(enabled = vm.step > 0) { vm.step-- }
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .imePadding()
    ) {
        if (vm.step > 0) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.step-- }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "পেছনে") }
                LinearProgressIndicator(
                    progress = { vm.step / (STEPS - 1).toFloat() },
                    modifier = Modifier.weight(1f).height(6.dp).clip(CircleShape),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    drawStopIndicator = {},
                )
                Text(
                    "${vm.step}/${STEPS - 1}",
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        when (vm.step) {
            0 -> WelcomeStep(vm)
            1 -> PermissionStep(vm)
            2 -> LoginStep(vm)
            3 -> OptionsStep(vm)
            else -> FinishStep(vm)
        }
    }
}

@Composable
private fun StepPage(
    icon: ImageVector,
    title: String,
    subtitle: String,
    button: String,
    enabled: Boolean = true,
    busy: Boolean = false,
    onButton: () -> Unit,
    secondary: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
        ) {
            Spacer(Modifier.height(16.dp))
            Box(
                Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp)) }
            Spacer(Modifier.height(20.dp))
            Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            content()
            Spacer(Modifier.height(24.dp))
        }
        Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
            secondary?.invoke()
            Button(
                onClick = onButton,
                enabled = enabled && !busy,
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.onPrimary)
                else Text(button, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun InfoRow(icon: ImageVector, title: String, text: String) {
    Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            contentAlignment = Alignment.Center
        ) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun NumberedStep(n: Int, done: Boolean, title: String, text: String? = null, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(28.dp).clip(CircleShape)
                .background(if (done) Success else MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            if (done) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
            else Text("$n", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (action != null) { Spacer(Modifier.height(8.dp)); action() }
        }
    }
}

@Composable
private fun CardBox(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
            .padding(16.dp)
    ) { content() }
}

// ---------------- steps ----------------

@Composable
private fun WelcomeStep(vm: MainViewModel) {
    StepPage(
        icon = Icons.Rounded.CloudUpload,
        title = "আপনার গ্যালারি, Telegram-এ নিরাপদে",
        subtitle = "ফোনের প্রতিটা ছবি আর ভিডিও নিজে থেকেই আপনার নিজের Telegram-এ জমা হবে, ফোল্ডার অনুযায়ী সাজানো।",
        button = "শুরু করি",
        onButton = { vm.step = 1 },
    ) {
        InfoRow(Icons.Rounded.Groups, "একটা প্রাইভেট \"Gallery\"", "অ্যাপ নিজেই তৈরি করবে, শুধু আপনি থাকবেন। অন্য কেউ দেখতে পারবে না।")
        InfoRow(Icons.Rounded.Topic, "প্রতিটা ফোল্ডারের আলাদা সেকশন", "Camera, WhatsApp Images, Screenshots… সব আলাদা আলাদা Topic-এ।")
        InfoRow(Icons.Rounded.Folder, "নতুন ফোল্ডারও নিজে থেকে", "নতুন ফোল্ডার বা নতুন ছবি এলেই অ্যাপ ধরে ফেলবে আর আপলোড করবে।")
        InfoRow(Icons.Rounded.Archive, "নিজে থেকেই Archive-এ", "চ্যাট লিস্ট পরিষ্কার থাকবে, দরকার হলে Archive থেকে খুলবেন।")
        InfoRow(Icons.Rounded.CloudUpload, "২ GB পর্যন্ত ভিডিও", "আপনার নিজের অ্যাকাউন্ট দিয়ে পাঠানো হয়, তাই বড় ভিডিওও যাবে।")
        Spacer(Modifier.height(8.dp))
        Text(
            "সেটআপ করতে ১ মিনিট লাগবে।",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PermissionStep(vm: MainViewModel) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val full = remember(tick) { Permissions.hasFullMedia(ctx) }
    val partial = remember(tick) { Permissions.hasPartialOnly(ctx) }
    val notif = remember(tick) { Permissions.hasNotifications(ctx) }
    var askedOnce by remember { mutableStateOf(false) }

    val mediaLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        askedOnce = true; tick++
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }

    fun openAppSettings() = ctx.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
    )

    StepPage(
        icon = Icons.Rounded.PhotoLibrary,
        title = "ছবি দেখার অনুমতি",
        subtitle = "ফোল্ডার আর ছবি খুঁজে পেতে অ্যাপের আপনার গ্যালারি পড়ার অনুমতি লাগবে। ছবি শুধু আপনার Telegram-এই যাবে।",
        button = if (full) "পরের ধাপ" else "অনুমতি দিন",
        onButton = {
            when {
                full -> vm.step = 2
                askedOnce || partial -> openAppSettings()
                else -> mediaLauncher.launch(Permissions.required())
            }
        },
    ) {
        CardBox {
            NumberedStep(1, full, "সব ছবি ও ভিডিও", if (full) "অনুমতি দেওয়া হয়েছে" else "\"সব অনুমতি দিন / Allow all\" বেছে নিন")
            if (partial) {
                Text(
                    "আপনি শুধু কিছু ছবি বেছে দিয়েছেন। সব ফোল্ডার ব্যাকআপ করতে সেটিংসে গিয়ে \"Photos and videos → Always allow all\" দিন।",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 42.dp, bottom = 8.dp)
                )
            }
            NumberedStep(
                2, notif, "নোটিফিকেশন (ঐচ্ছিক)", "আপলোডের অগ্রগতি দেখানোর জন্য",
                action = if (!notif && android.os.Build.VERSION.SDK_INT >= 33) {
                    {
                        OutlinedButton(onClick = { notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) {
                            Icon(Icons.Rounded.Notifications, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("চালু করুন")
                        }
                    }
                } else null
            )
        }
        if (askedOnce && !full && !partial) {
            Spacer(Modifier.height(12.dp))
            Text(
                "অনুমতি পাওয়া যায়নি। নিচের বাটনে চাপ দিয়ে সেটিংস থেকে \"Photos and videos\" চালু করুন।",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun LoginStep(vm: MainViewModel) {
    val auth by vm.auth.collectAsStateWithLifecycle()
    var input by remember(auth::class) { mutableStateOf("") }
    val err = vm.loginError

    data class Ui(val title: String, val sub: String, val label: String, val button: String,
                  val keyboard: KeyboardType, val password: Boolean = false)

    val ui = when (val a = auth) {
        is Auth.WaitPhone -> Ui("Telegram-এ লগইন করুন", "যে নম্বরে আপনার Telegram অ্যাকাউন্ট আছে সেটা দিন। আপনার ছবি এই অ্যাকাউন্ট থেকেই আপনার Gallery-তে যাবে।", "ফোন নম্বর (+880…)", "কোড পাঠান", KeyboardType.Phone)
        is Auth.WaitCode -> Ui("কোডটা লিখুন",
            if (a.inTelegram) "আপনার ফোনের Telegram অ্যাপে \"Telegram\" নামের চ্যাটে একটা লগইন কোড এসেছে (${a.phone})।"
            else "${a.phone} নম্বরে SMS-এ একটা কোড পাঠানো হয়েছে।",
            "লগইন কোড", "লগইন করুন", KeyboardType.NumberPassword)
        is Auth.WaitPassword -> Ui("২-ধাপের পাসওয়ার্ড", "আপনার অ্যাকাউন্টে Two-Step Verification চালু আছে। Telegram-এর ক্লাউড পাসওয়ার্ডটা দিন।" +
            (if (a.hint.isNotBlank()) " (ইঙ্গিত: ${a.hint})" else ""), "পাসওয়ার্ড", "লগইন করুন", KeyboardType.Password, password = true)
        is Auth.WaitEmail -> Ui("ইমেইল দিন", "Telegram এই লগইনের জন্য একটা ইমেইল চাইছে।", "ইমেইল", "পরের ধাপ", KeyboardType.Email)
        is Auth.WaitEmailCode -> Ui("ইমেইলের কোড", "${a.pattern} ঠিকানায় একটা কোড পাঠানো হয়েছে।", "কোড", "লগইন করুন", KeyboardType.NumberPassword)
        else -> null
    }

    if (auth is Auth.Ready) {
        StepPage(
            icon = Icons.Rounded.Check,
            title = "লগইন হয়েছে",
            subtitle = "${vm.prefs.accountName.ifBlank { "আপনার অ্যাকাউন্ট" }} ${vm.prefs.accountPhone.let { if (it.isNotBlank()) "(+$it)" else "" }}",
            button = "পরের ধাপ",
            onButton = { vm.step = 3 },
        ) {
            Text("এই অ্যাকাউন্টেই Gallery তৈরি হবে আর ছবিগুলো যাবে।", style = MaterialTheme.typography.bodyLarge)
        }
        return
    }
    if (ui == null) {
        StepPage(
            icon = Icons.Rounded.SmartToy,
            title = if (auth is Auth.Problem) "সমস্যা হয়েছে" else "Telegram চালু হচ্ছে…",
            subtitle = (auth as? Auth.Problem)?.message ?: "একটু অপেক্ষা করুন",
            button = "আবার চেষ্টা",
            busy = auth is Auth.Loading || auth is Auth.LoggingOut,
            onButton = { vm.changeNumber() },
        ) {}
        return
    }
    StepPage(
        icon = Icons.Rounded.SmartToy,
        title = ui.title,
        subtitle = ui.sub,
        button = ui.button,
        enabled = input.isNotBlank(),
        busy = vm.loginBusy,
        onButton = {
            when (auth) {
                is Auth.WaitPhone -> vm.submitPhone(input)
                is Auth.WaitCode -> vm.submitCode(input)
                is Auth.WaitPassword -> vm.submitPassword(input)
                is Auth.WaitEmail -> vm.submitEmail(input)
                is Auth.WaitEmailCode -> vm.submitEmailCode(input)
                else -> {}
            }
        },
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text(ui.label) },
            singleLine = true,
            isError = err != null,
            supportingText = err?.let { { Text(it) } },
            visualTransformation = if (ui.password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = ui.keyboard, imeAction = ImeAction.Done),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        if (auth is Auth.WaitCode || auth is Auth.WaitPassword) {
            Row {
                if (auth is Auth.WaitCode) TextButton(onClick = { vm.resendCode() }) { Text("আবার কোড পাঠান") }
                TextButton(onClick = { vm.changeNumber() }) { Text("নম্বর বদলান") }
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "লগইন শুধু এই ফোনেই থাকে। অ্যাপ আপনার অ্যাকাউন্ট দিয়ে শুধু Gallery গ্রুপ তৈরি করে আর সেখানে ছবি পাঠায়, অন্য কিছু করে না।",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun OptionsStep(vm: MainViewModel) {
    var existing by remember { mutableStateOf(vm.prefs.backupExisting) }
    var original by remember { mutableStateOf(vm.prefs.originalQuality) }
    var wifi by remember { mutableStateOf(vm.prefs.wifiOnly) }
    StepPage(
        icon = Icons.Rounded.PhotoLibrary,
        title = "কীভাবে ব্যাকআপ হবে?",
        subtitle = "পরে সেটিংস থেকে যেকোনো সময় বদলাতে পারবেন।",
        button = "পরের ধাপ",
        onButton = {
            vm.updateSetting({ backupExisting = existing; originalQuality = original; wifiOnly = wifi })
            vm.step = 4
        },
    ) {
        SectionLabel("কোন ছবিগুলো")
        ChoiceCard(existing, "আগের সব + নতুন", "ফোনে এখন যা আছে সব, আর এরপর থেকে নতুনগুলোও") { existing = true }
        ChoiceCard(!existing, "শুধু এখন থেকে নতুনগুলো", "আগের ছবি বাদ, আজ থেকে তোলা/আসা ছবি যাবে") { existing = false }
        Spacer(Modifier.height(16.dp))
        SectionLabel("কোয়ালিটি")
        ChoiceCard(!original, "গ্যালারি ভিউ", "Telegram-এ সুন্দর ছবি/ভিডিও হিসেবে দেখাবে, একটু কমপ্রেস হয়") { original = false }
        ChoiceCard(original, "অরিজিনাল ফাইল", "পুরো কোয়ালিটি ঠিক রেখে ফাইল হিসেবে যাবে") { original = true }
        Spacer(Modifier.height(16.dp))
        SectionLabel("ইন্টারনেট")
        ChoiceCard(!wifi, "Wi-Fi ও মোবাইল ডাটা", "যেকোনো ইন্টারনেটে আপলোড হবে") { wifi = false }
        ChoiceCard(wifi, "শুধু Wi-Fi", "মোবাইল ডাটা খরচ হবে না") { wifi = true }
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp, start = 4.dp)
    )
}

@Composable
private fun ChoiceCard(selected: Boolean, title: String, text: String, onClick: () -> Unit) {
    val border = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceContainerLowest)
            .border(if (selected) 2.dp else 1.dp, border, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Box(
            Modifier.size(22.dp).clip(CircleShape)
                .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                .border(2.dp, border, CircleShape),
            contentAlignment = Alignment.Center
        ) { if (selected) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(14.dp)) }
    }
}

@SuppressLint("BatteryLife")
@Composable
private fun FinishStep(vm: MainViewModel) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val battery = remember(tick) { vm.isIgnoringBattery() }
    StepPage(
        icon = Icons.Rounded.Archive,
        title = "প্রায় শেষ!",
        subtitle = "শুরু চাপলে অ্যাপ নিজেই \"Gallery\" গ্রুপ তৈরি করবে, Topics চালু করবে আর Archive-এ রেখে দেবে।",
        button = "ব্যাকআপ শুরু করুন",
        busy = vm.creating,
        onButton = { vm.finishSetup() },
    ) {
        CardBox {
            NumberedStep(
                1, battery, "ব্যাকগ্রাউন্ডে চলতে দিন",
                "না দিলে ফোন অ্যাপটাকে মাঝে মাঝে বন্ধ করে দিতে পারে, তখন বড় ভিডিও আপলোড মাঝপথে থেমে যাবে",
                action = if (!battery) {
                    {
                        OutlinedButton(onClick = {
                            runCatching {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                                )
                            }
                        }) {
                            Icon(Icons.Rounded.BatteryChargingFull, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("অনুমতি দিন")
                        }
                    }
                } else null
            )
            NumberedStep(2, false, "Gallery তৈরি ও Archive", "নিচের বাটন চাপলেই হয়ে যাবে, আপনাকে কিছু করতে হবে না")
        }
        vm.createError?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "প্রতিটা ফোল্ডারের জন্য Gallery-তে আলাদা Topic তৈরি হবে আর ছবি-ভিডিওগুলো সেখানে জমা হবে।",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Start
        )
    }
}

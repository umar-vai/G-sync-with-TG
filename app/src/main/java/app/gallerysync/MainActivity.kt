package app.gallerysync

import android.os.Bundle
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import app.gallerysync.ui.ThemeMode
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.gallerysync.ui.AppTheme
import app.gallerysync.ui.AccountsScreen
import app.gallerysync.ui.AppsScreen
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.PhotoLibrary
import app.gallerysync.ui.GalleryScreen
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import app.gallerysync.ui.HomeScreen
import app.gallerysync.ui.SettingsScreen
import app.gallerysync.ui.SetupScreen

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private val galleryVm: GalleryViewModel by viewModels()

    override fun onStart() {
        super.onStart()
        Updater.inForeground = true
    }

    override fun onStop() {
        Updater.inForeground = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val sysDark = isSystemInDarkTheme()
            val dark = when (vm.themeMode) {
                ThemeMode.SYSTEM -> sysDark
                ThemeMode.LIGHT -> false
                else -> true
            }
            DisposableEffect(dark) {
                // Status bar icons must stay visible on the chosen background.
                val bar = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
                onDispose { }
            }
            AppTheme(vm.themeMode, vm.accent) {
                LifecycleResumeEffect(Unit) {
                    vm.onResume()
                    onPauseOrDispose { }
                }
                var tab by rememberSaveable { mutableIntStateOf(0) }
                if (!vm.setupDone) {
                    SetupScreen(vm)
                } else {
                    BackHandler(enabled = tab != 0) { tab = 0 }
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f)) {
                            AnimatedContent(
                                targetState = tab,
                                transitionSpec = { fadeIn() togetherWith fadeOut() },
                                label = "tab",
                            ) { t ->
                                when (t) {
                                    1 -> GalleryScreen(galleryVm)
                                    2 -> AccountsScreen(vm)
                                    3 -> AppsScreen(vm)
                                    4 -> SettingsScreen(vm, onBack = { tab = 0 })
                                    else -> HomeScreen(vm, onOpenSettings = { tab = 4 })
                                }
                            }
                        }
                        // The full-screen photo viewer hides the tabs.
                        if (!(tab == 1 && galleryVm.viewing != null)) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                            listOf(
                                Triple("ব্যাকআপ", Icons.Rounded.CloudUpload, 0),
                                Triple("গ্যালারি", Icons.Rounded.PhotoLibrary, 1),
                                Triple("জিমেইল", Icons.Rounded.Email, 2),
                                Triple("অ্যাপ", Icons.Rounded.Apps, 3),
                                Triple("সেটিংস", Icons.Rounded.Settings, 4),
                            ).forEach { (label, icon, i) ->
                                NavigationBarItem(
                                    selected = tab == i,
                                    onClick = { tab = i },
                                    icon = { Icon(icon, null) },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

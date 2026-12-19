package io.github.satiety83.familienkalender

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.satiety83.familienkalender.ui.FamilyTheme
import io.github.satiety83.familienkalender.ui.MainScreen
import io.github.satiety83.familienkalender.ui.SettingsScreen
import io.github.satiety83.familienkalender.ui.SetupScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: FamilyViewModel = viewModel()
            val isTablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
            val s = vm.ui

            // Wandmodus: Bildschirm anlassen (auf dem Tablet standardmäßig an)
            val keepOn = s.keepScreenOn ?: isTablet
            LaunchedEffect(keepOn) {
                if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            LaunchedEffect(s.immersive) {
                val c = WindowCompat.getInsetsController(window, window.decorView)
                if (s.immersive) {
                    c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    c.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    c.show(WindowInsetsCompat.Type.systemBars())
                }
            }

            FamilyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.safeDrawingPadding()) {
                        App(vm, isTablet)
                    }
                }
            }
        }
    }
}

@Composable
private fun App(vm: FamilyViewModel, isTablet: Boolean) {
    var screen by rememberSaveable { mutableStateOf("main") }

    // Daten nur abfragen, solange die App im Vordergrund ist.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, vm.ui.configured) {
        if (vm.ui.configured) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.pollLoop() }
        }
    }

    when {
        !vm.ui.configured -> SetupScreen(vm)
        screen == "settings" -> {
            BackHandler { screen = "main" }
            SettingsScreen(vm, isTablet, onBack = { screen = "main" })
        }
        else -> MainScreen(vm, isTablet, onSettings = { screen = "settings" })
    }
}

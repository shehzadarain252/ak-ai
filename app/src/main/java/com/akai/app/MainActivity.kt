package com.akai.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.akai.app.ui.AssistantViewModel
import com.akai.app.ui.UiEvent
import com.akai.app.ui.screens.AssistantScreen
import com.akai.app.ui.screens.PermissionsScreen
import com.akai.app.ui.screens.SettingsScreen
import com.akai.app.ui.theme.AKAITheme
import com.akai.app.voice.WakeWordService
import kotlinx.coroutines.launch

/**
 * Single-activity app. No login, no onboarding — the assistant screen
 * is the launch screen. Handles the runtime permission dialogs, the
 * "Hey AK" wake-word broadcast, and navigation between the three
 * screens (assistant / settings / permissions).
 */
class MainActivity : ComponentActivity() {

    companion object {
        /** Open the app and start listening immediately (wake-word tap). */
        const val EXTRA_AUTO_LISTEN = "com.akai.app.AUTO_LISTEN"
    }

    private val viewModel: AssistantViewModel by viewModels()

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        // Single-permission requests are always one at a time; the
        // ViewModel tracks which permission was asked for.
        viewModel.onLastPermissionResult(granted)
    }

    private val requestMultiplePermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        results.forEach { (permission, granted) ->
            if (granted) viewModel.onPermissionGranted(permission)
            else viewModel.onPermissionDenied(permission)
        }
    }

    private val wakeWordReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == WakeWordService.ACTION_WAKE_WORD) {
                viewModel.startListening()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The 3-arg registerReceiver with RECEIVER_NOT_EXPORTED needs
        // API 33+; older devices use the 2-arg call.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                wakeWordReceiver,
                IntentFilter(WakeWordService.ACTION_WAKE_WORD),
                RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(wakeWordReceiver, IntentFilter(WakeWordService.ACTION_WAKE_WORD))
        }

        lifecycleScope.launch {
            viewModel.events.collect { event ->
                when (event) {
                    is UiEvent.RequestPermission -> {
                        requestPermissionLauncher.launch(event.permission)
                    }
                    is UiEvent.RequestPermissions -> {
                        requestMultiplePermissionsLauncher.launch(event.permissions.toTypedArray())
                    }
                }
            }
        }

        if (intent?.getBooleanExtra(EXTRA_AUTO_LISTEN, false) == true) {
            viewModel.startListening()
        }

        setContent {
            AKAITheme {
                val navController = rememberNavController()
                NavHost(navController = navController, startDestination = "assistant") {
                    composable("assistant") {
                        AssistantScreen(
                            viewModel = viewModel,
                            onSettingsClick = { navController.navigate("settings") },
                            onPermissionsClick = { navController.navigate("permissions") }
                        )
                    }
                    composable("settings") {
                        SettingsScreen(
                            viewModel = viewModel,
                            onBack = { navController.popBackStack() },
                            onPermissionsClick = { navController.navigate("permissions") }
                        )
                    }
                    composable("permissions") {
                        PermissionsScreen(
                            viewModel = viewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_AUTO_LISTEN, false) == true) {
            viewModel.startListening()
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(wakeWordReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}

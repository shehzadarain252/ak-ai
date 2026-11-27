package com.akai.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.akai.app.ui.AssistantViewModel
import com.akai.app.ui.theme.AkaiGreen

/**
 * Permission management: every permission AK AI uses, what it is for,
 * whether it is granted, and a button to grant it. Permissions are only
 * asked when the feature that needs them is used.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsScreen(
    viewModel: AssistantViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var refreshTick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Re-check statuses every time the screen comes back to the front
    // (e.g. after the user returns from system settings).
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    @Suppress("UNUSED_EXPRESSION")
    refreshTick // read so the composition re-runs when it changes

    val items = listOf(
        PermissionItem(
            permission = Manifest.permission.RECORD_AUDIO,
            title = "Microphone",
            description = "Required. Without it AK AI cannot hear you.",
            required = true
        ),
        PermissionItem(
            permission = Manifest.permission.READ_CONTACTS,
            title = "Contacts",
            description = "Lets AK AI call and message people by name.",
            required = false
        ),
        PermissionItem(
            permission = Manifest.permission.CALL_PHONE,
            title = "Phone calls",
            description = "Lets AK AI place calls after your confirmation.",
            required = false
        ),
        PermissionItem(
            permission = Manifest.permission.SEND_SMS,
            title = "SMS",
            description = "Lets AK AI send text messages after your confirmation.",
            required = false
        ),
        PermissionItem(
            permission = Manifest.permission.CAMERA,
            title = "Camera (flashlight)",
            description = "Only used to switch the flashlight on and off.",
            required = false
        ),
        PermissionItem(
            permission = Manifest.permission.POST_NOTIFICATIONS,
            title = "Notifications",
            description = "Used by the “Hey AK” wake-word listener.",
            required = false
        )
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Permissions") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                "AK AI asks for each permission only when the feature that needs it is used. " +
                    "Denying an optional permission only disables that feature — the rest keeps working."
            )
            Spacer(modifier = Modifier.height(12.dp))
            items.forEach { item ->
                val granted = isGranted(context, item.permission)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(item.title, fontWeight = FontWeight.SemiBold)
                            if (item.required) {
                                Text("  • Required", color = AkaiGreen)
                            }
                        }
                        Text(item.description)
                        Text(
                            if (granted) "Granted" else "Not granted",
                            color = if (granted) AkaiGreen else Color.Gray,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (!granted) {
                        Button(onClick = { viewModel.requestPermission(item.permission) }) {
                            Text("Grant")
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            OutlinedButton(
                onClick = {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                    context.startActivity(intent)
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Open app settings") }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

private data class PermissionItem(
    val permission: String,
    val title: String,
    val description: String,
    val required: Boolean
)

private fun isGranted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

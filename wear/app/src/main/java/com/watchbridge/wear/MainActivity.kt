package com.watchbridge.wear

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.ContextCompat
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = intent.getIntExtra(EXTRA_PAGE, 0)
        setContent { MaterialTheme { BridgeScreen(page) } }
    }

    companion object {
        const val EXTRA_PAGE = "page"
        const val PAGE_MUSIC = 3
    }
}

@Composable
fun BridgeScreen(initialPage: Int = 0) {
    val context = LocalContext.current
    val s by BridgeState.status.collectAsState()
    var granted by remember { mutableStateOf(Permissions.granted(context)) }
    var contactsGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED
        )
    }
    val contactsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        contactsGranted = it.values.all { ok -> ok }
    }
    val backgroundLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = Permissions.granted(context)
        if (granted) {
            BridgeService.start(context)
            // Background heart-rate access must be requested on its own, after BODY_SENSORS.
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.BODY_SENSORS_BACKGROUND)
                != PackageManager.PERMISSION_GRANTED
            ) backgroundLauncher.launch(Manifest.permission.BODY_SENSORS_BACKGROUND)
        }
    }

    // Opening the app starts the bridge, unless the user explicitly stopped it.
    LaunchedEffect(granted) {
        if (granted && !BridgeState.status.value.running &&
            BridgeService.prefs(context).getBoolean(BridgeService.KEY_ENABLED, true)
        ) BridgeService.start(context)
    }

    if (!granted) {
        Onboarding(onGrant = { launcher.launch(Permissions.required) })
    } else {
        WatchPages(
            s = s,
            initialPage = initialPage,
            contactsGranted = contactsGranted,
            onAllowContacts = {
                contactsLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
            },
            onToggleBridge = { if (s.running) BridgeService.stop(context) else BridgeService.start(context) },
        )
    }
}

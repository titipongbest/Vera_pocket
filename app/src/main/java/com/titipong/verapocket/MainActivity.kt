package com.titipong.verapocket

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import com.titipong.verapocket.ui.VaultViewModel
import com.titipong.verapocket.ui.VeraPocketApp
import com.titipong.verapocket.ui.theme.VeraPocketTheme

class MainActivity : ComponentActivity() {

    private val viewModel: VaultViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.refreshNotificationPermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        com.titipong.verapocket.service.VaultGuardService.ensureChannel(this)
        if (com.titipong.verapocket.service.VaultSessionManager.activeSession.value == null) {
            val appCtx = applicationContext
            kotlin.concurrent.thread(name = "VeraPocketStagedPurge", isDaemon = true) {
                runCatching {
                    com.titipong.verapocket.guard.AndroidContentBlockSource.purgeStagedContainers(appCtx)
                }
            }
        }
        requestNotificationPermissionIfNeeded()
        handleIncomingContainerIntent(intent)

        setContent {
            val state by viewModel.uiState.collectAsState()

            LaunchedEffect(state.flagSecureEnabled) {
                if (state.flagSecureEnabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            VeraPocketTheme {
                VeraPocketApp(
                    state = state,
                    viewModel = viewModel
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshNotificationPermission()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingContainerIntent(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun handleIncomingContainerIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val dataUri = intent.data
            if (dataUri != null) {
                viewModel.prepareUnlockUri(dataUri)
            }
        }
    }
}

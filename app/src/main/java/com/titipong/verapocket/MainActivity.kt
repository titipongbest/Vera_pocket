package com.titipong.verapocket

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.titipong.verapocket.ui.VaultViewModel
import com.titipong.verapocket.ui.VeraPocketApp
import com.titipong.verapocket.ui.theme.VeraPocketTheme

class MainActivity : ComponentActivity() {

    private val viewModel: VaultViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingContainerIntent(intent)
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

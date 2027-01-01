package com.raceanime.dayplay

import android.app.PictureInPictureParams
import android.content.Intent
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.raceanime.dayplay.ui.DayPlayRoot
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as DayPlayApp
        handleDeepLink(intent, app)
        setContent {
            DayPlayRoot(
                app = app,
                onEnterPip = { enterVideoPip() },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent, application as DayPlayApp)
    }

    private fun handleDeepLink(intent: Intent?, app: DayPlayApp) {
        val uri = intent?.data ?: return
        if (uri.scheme.equals("stremio", ignoreCase = true)) {
            lifecycleScope.launch {
                app.registry.addAndSyncRepo(uri.toString())
            }
        }
    }

    fun enterVideoPip() {
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .build()
        runCatching { enterPictureInPictureMode(params) }
    }
}

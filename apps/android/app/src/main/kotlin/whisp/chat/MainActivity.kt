package whisp.chat

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import whisp.chat.ui.app.WhispApp
import whisp.chat.ui.theme.WhispTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A recreated activity still carries the original intent; it was handled then.
        if (savedInstanceState == null) handleAuthCallback(intent)
        setContent {
            WhispTheme { WhispApp(appContainer) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAuthCallback(intent)
    }

    override fun onStart() {
        super.onStart()
        appContainer.bootstrapper.onForeground()
    }

    private fun handleAuthCallback(intent: Intent) {
        appContainer.developerSignIn?.let { dev ->
            dev.sessionToken(intent)?.let(dev::signIn)
        }
        val data = intent.data ?: return
        appContainer.authCallbacks.offer(data.scheme, data.toString())
    }
}

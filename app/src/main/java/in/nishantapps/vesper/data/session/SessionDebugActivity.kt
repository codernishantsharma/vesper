package `in`.nishantapps.vesper.data.session

import `in`.nishantapps.vesper.BuildConfig
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * DEBUG-ONLY screen that runs the challenge and shows the acquired token.
 *
 *   adb shell am start -n in.nishantapps.vesper/in.nishantapps.vesper.data.session.SessionDebugActivity
 *   adb logcat -s VesperSession
 *
 * Finishes immediately in release builds.
 */
class SessionDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) {
            finish()
            return
        }
        setContent { MaterialTheme {
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                SessionDebugScreen()
                SessionChallengeLayer()
            }
        } }
    }
}

@Composable
private fun SessionDebugScreen() {
    val scope = rememberCoroutineScope()
    val stage by VesperSession.stage.collectAsState()
    val session by VesperSession.session.collectAsState()
    var manual by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Vesper session token · debug", style = MaterialTheme.typography.titleMedium)
        Text("stage: $stage")
        Text("expiry: ${if (VesperSession.expiry == 0L) "—" else "${(VesperSession.expiry - System.currentTimeMillis() / 1000L)}s left"}")

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    status = "working…"
                    val t = VesperSession.ensure()
                    status = if (t.isEmpty()) "failed — see logcat" else "ok, ${t.length} chars"
                }
            }) { Text("Get token") }
            OutlinedButton(onClick = {
                VesperSession.clear()
                status = "cleared"
            }) { Text("Clear") }
            OutlinedButton(onClick = {
                VesperSession.cancelChallenge()
                status = "challenge cancelled"
            }) { Text("Cancel") }
        }

        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)

        SelectionContainer {
            Text(
                session.ifEmpty { "(no token yet)" },
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
        }
        if (session.isNotEmpty()) {
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(session)) }) { Text("Copy token") }
        }

        Spacer(Modifier.height(8.dp))
        Text("Manual path (paste a challenge token you already have)", style = MaterialTheme.typography.labelMedium)
        OutlinedTextField(
            value = manual,
            onValueChange = { manual = it },
            singleLine = false,
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("challenge token") },
        )
        OutlinedButton(
            enabled = manual.isNotBlank(),
            onClick = {
                scope.launch {
                    val t = VesperSession.exchangeManually(manual)
                    status = if (t.isEmpty()) "exchange failed — see logcat" else "exchanged ok"
                }
            },
        ) { Text("Exchange") }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick={ VesperSession.startPreview() }) { Text("Preview verification UI (offline)") }
    }
}

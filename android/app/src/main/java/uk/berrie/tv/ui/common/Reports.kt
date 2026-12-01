package uk.berrie.tv.ui.common

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import uk.berrie.tv.data.AppState

/**
 * Asked once, after the first sign-in: may the app send error reports?
 *
 * Only the error itself goes to the server: the type, the message with its
 * stack trace, the app version, the device model and the Android version.
 * No passwords, no tokens, no viewing history. The answer can be changed in
 * the settings.
 */
@Composable
fun ErrorReportsDialog(state: AppState) {
    val ask by state.askErrorReports.collectAsState()
    if (!ask) return
    AlertDialog(
        onDismissRequest = { state.setErrorReports(false) },
        title = { Text("Send error reports?") },
        text = {
            Text("If something goes wrong, Berrie TV can send the error to your server, so we can " +
                "see a clear list of what is going wrong. It sends the kind of error, the message " +
                "with its stack trace, the app version, the device model and the Android version. " +
                "Nothing else: no passwords, no tokens, no viewing history. You can change this in the settings.")
        },
        confirmButton = { Button(onClick = { state.setErrorReports(true) }) { Text("Yes, send them") } },
        dismissButton = { TextButton(onClick = { state.setErrorReports(false) }) { Text("No thanks") } },
    )
}

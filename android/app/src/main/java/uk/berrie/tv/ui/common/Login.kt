package uk.berrie.tv.ui.common

import uk.berrie.tv.data.T
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uk.berrie.tv.data.AppState
import uk.berrie.tv.data.KNOWN_SERVERS
import uk.berrie.tv.data.SessionState
import uk.berrie.tv.data.Viewer

/** Sign in with the normal account (same email and password as /admin). */
@Composable
fun LoginScreen(state: AppState, signedOut: SessionState.SignedOut) {
    var server by remember { mutableStateOf(signedOut.server.ifBlank { KNOWN_SERVERS.first().first }) }
    var email by remember { mutableStateOf(signedOut.email) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var choose by remember { mutableStateOf<List<Viewer>>(emptyList()) }
    val scope = rememberCoroutineScope()

    fun submit(viewerId: Long? = null) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            val e = state.login(server, email, password, viewerId)
            busy = false
            when {
                e == null -> Unit
                e.code == "CHOOSE_VIEWER" -> choose = e.viewers
                else -> error = e.message?.let { T(it) }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        // the sign-in form on a glass panel over the aurora
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().glass(androidx.compose.foundation.shape.RoundedCornerShape(28.dp)).padding(24.dp)) {
            if (uk.berrie.tv.data.Themes.crest(ThemeNow.spec.id) != null) ThemeCrest(64.dp)      // a club theme: the crest
            else androidx.compose.foundation.layout.Box(
                Modifier.size(64.dp).background(MaterialTheme.colorScheme.primaryContainer, androidx.compose.foundation.shape.RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center,
            ) { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.LiveTv, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(34.dp)) }
            Spacer(Modifier.height(16.dp))
            Text("Berrie TV", style = MaterialTheme.typography.displaySmall.merge(logoStyle))
            Text(T("Sign in with your Berrie TV account"), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
            if (choose.isNotEmpty()) {
                Text(T("Which viewer does this device watch as?"), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                choose.forEach { v ->
                    Button(onClick = { submit(v.id) }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), enabled = !busy) { Text(v.name) }
                }
                TextButton(onClick = { choose = emptyList() }) { Text(T("Back")) }
            } else {
                Text(T("Server"), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KNOWN_SERVERS.forEach { (url, label) ->
                        FilterChip(selected = server == url, onClick = { server = url }, label = { Text(label) })
                    }
                }
                OutlinedTextField(server, { server = it }, label = { Text(T("Server address")) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(email, { email = it }, label = { Text(T("Email")) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next))
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(password, { password = it }, label = { Text(T("Password")) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { submit() }))
                Spacer(Modifier.height(16.dp))
                Button(onClick = { submit() }, enabled = !busy && email.isNotBlank() && password.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                    if (busy) CircularProgressIndicator(Modifier.height(18.dp)) else Text(T("Sign in"))
                }
                Text(
                    T("The Pi and srv01 each have their own accounts and recordings."),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp),
                )
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp)) }
        }
    }
}

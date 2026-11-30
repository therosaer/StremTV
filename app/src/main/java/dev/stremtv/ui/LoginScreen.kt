package dev.stremtv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.OutlinedButton
import androidx.tv.material3.Text

/**
 * D-pad friendly text field: shows a focusable box; the keyboard only opens when it is clicked,
 * so moving focus with the remote never gets trapped inside an IME.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TvField(value: String, onChange: (String) -> Unit, label: String, type: KeyboardType, secret: Boolean) {
    var editing by remember { mutableStateOf(false) }
    val boxFocus = remember { FocusRequester() }
    val fieldFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var started by remember { mutableStateOf(false) }

    LaunchedEffect(editing) {
        if (editing) { fieldFocus.requestFocus(); keyboard?.show() }
        else if (started) boxFocus.requestFocus()
        started = true
    }

    if (editing) {
        OutlinedTextField(
            value, onChange, Modifier.width(420.dp).focusRequester(fieldFocus), singleLine = true,
            label = { Text(label) },
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { editing = false }),
        )
    } else {
        Surface(
            onClick = { editing = true },
            modifier = Modifier.width(420.dp).height(56.dp).focusRequester(boxFocus),
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
            colors = ClickableSurfaceDefaults.colors(containerColor = Color.White.copy(.08f), focusedContainerColor = Color.White.copy(.18f)),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
        ) {
            Box(Modifier.fillMaxSize().padding(horizontal = 16.dp), Alignment.CenterStart) {
                val shown = if (value.isEmpty()) label else if (secret) "•".repeat(value.length) else value
                Text(shown, color = if (value.isEmpty()) TextMuted else TextPrimary, maxLines = 1)
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun LoginScreen(vm: AppViewModel) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val error by vm.error.collectAsState()
    val busy by vm.busy.collectAsState()

    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Sign in with your Stremio account", fontSize = 28.sp, fontWeight = FontWeight.Medium)
        Text("Your addons, library and watch progress stay in sync", color = TextSecondary)
        TvField(email, { email = it }, "Email", KeyboardType.Email, false)
        TvField(password, { password = it }, "Password", KeyboardType.Password, true)
        error?.let { Text(it, color = Color(0xFFFF6B6B)) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { vm.login(email.trim(), password) }, enabled = !busy && email.isNotBlank() && password.isNotEmpty()) {
                Text(if (busy) "Signing in…" else "Sign in")
            }
            OutlinedButton(onClick = { vm.skipLogin() }) { Text("Skip for now") }
        }
    }
}

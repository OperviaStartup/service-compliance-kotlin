package com.opervia.example.serviceCompliance.features.iam.presentation.login

import android.net.Uri
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.launch
import retrofit2.HttpException

private const val TERMS_URL = "https://operviastartup.github.io/service-compliance-landingpage/terminos.html"
private val invitationCode = Regex("[A-Za-z0-9_-]{43}")

@Composable
fun InvitationActivationScreen(
    activate: suspend (String, String) -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var invitation by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var termsRead by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var activated by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = onBack) {
            Text("Volver al inicio de sesión")
        }
        Text(if (activated) "Cuenta activa" else "Activa tu cuenta", style = MaterialTheme.typography.headlineSmall)
        if (activated) {
            Text("Ya puedes iniciar sesión con tu correo o documento y la contraseña de tu cuenta.")
            return@Column
        }
        Text("Pega el enlace o el código de la invitación que te entregó el administrador.")
        OutlinedTextField(
            value = invitation, onValueChange = { invitation = it },
            label = { Text("Enlace o código de invitación") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), enabled = !loading
        )
        Text("Usa al menos 12 caracteres para tu nueva contraseña.")
        OutlinedTextField(
            value = password, onValueChange = { password = it },
            label = { Text("Nueva contraseña") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), enabled = !loading,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
        )
        OutlinedTextField(
            value = confirmation, onValueChange = { confirmation = it },
            label = { Text("Repite la contraseña") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), enabled = !loading,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
        )
        TextButton(onClick = {
            try {
                uriHandler.openUri(TERMS_URL)
            } catch (_: IllegalArgumentException) {
                error = "No se pudieron abrir los términos. Consúltalos en el pie de página de Opervia."
            }
        }) { Text("Términos y condiciones") }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
                .toggleable(value = termsRead, enabled = !loading, role = Role.Checkbox) { termsRead = it }
                .padding(vertical = 8.dp)
        ) {
            Checkbox(checked = termsRead, onCheckedChange = null, enabled = !loading)
            Text("He leído los términos del piloto")
        }
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        Button(
            enabled = termsRead && !loading,
            onClick = {
                val token = extractInvitationCode(invitation)
                when {
                    token == null -> error = "Revisa el enlace o código de la invitación."
                    password.length < 12 || password.toByteArray().size > 72 || password.isBlank() ->
                        error = "Usa al menos 12 caracteres y una contraseña de hasta 72 bytes."
                    password != confirmation -> error = "Las contraseñas no coinciden."
                    else -> {
                        loading = true
                        error = null
                        scope.launch {
                            try {
                                activate(token, password)
                                invitation = ""
                                password = ""
                                confirmation = ""
                                activated = true
                            } catch (exception: HttpException) {
                                error = if (exception.code() == 409) {
                                    "La invitación ya no está disponible. Solicita una nueva al administrador."
                                } else {
                                    "La cuenta no pudo activarse. Revisa los datos e inténtalo de nuevo."
                                }
                            } catch (_: IOException) {
                                error = "No se pudo conectar. Conserva la invitación e inténtalo de nuevo."
                            } finally {
                                loading = false
                            }
                        }
                    }
                }
            }
        ) { Text(if (loading) "Activando…" else "Activar cuenta") }
    }
}

private fun extractInvitationCode(input: String): String? {
    val value = input.trim()
    if (invitationCode.matches(value)) return value
    val uri = Uri.parse(value)
    if (uri.scheme != "opervia" || uri.authority != "invitations" || uri.path != "/accept") return null
    return uri.getQueryParameters("token").singleOrNull()?.takeIf(invitationCode::matches)
}

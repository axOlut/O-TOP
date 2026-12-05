package com.axolut.otop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import com.axolut.otop.MainActivity
import com.axolut.otop.R
import com.axolut.otop.Screen
import com.axolut.otop.data.*
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.launch
import org.json.JSONObject

// ---------------------------------------------------------------- connexion (email + code, ou Google)
@Composable
fun LoginScreen(onSignedIn: (first: Boolean) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var gid by remember { mutableStateOf(Prefs.googleClientId) }
    LaunchedEffect(Unit) { runCatching { Api.get("/api/config") }.onSuccess { gid = it.str("googleClientId"); Prefs.googleClientId = gid } }

    fun finish(r: JSONObject) {
        Prefs.token = r.getString("token")
        val u = r.getJSONObject("user")
        Prefs.me = u
        onSignedIn(u.str("phone").isEmpty() || u.str("name") == u.str("email").substringBefore("@"))
    }
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch { try { block() } catch (e: Exception) { ctx.toast(ctx.errorText(e)) } finally { busy = false } }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding().imePadding().padding(horizontal = 22.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(painterResource(R.drawable.logo), contentDescription = "O'TOP", modifier = Modifier.size(140.dp).clip(RoundedCornerShape(22.dp)))
        Text(t("welcome"), fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(t("tagline"), color = C.muted, textAlign = TextAlign.Center)
        listOf("pitch1", "pitch2", "pitch3").forEach {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.surface).border(1.dp, C.line, RoundedCornerShape(11.dp)).padding(10.dp)) {
                Text("✓  ", color = C.brand, fontWeight = FontWeight.ExtraBold)
                Text(t(it), fontSize = 14.5.sp)
            }
        }
        if (!sent) {
            Field(t("email"), email, { email = it.trim() }, email = true, placeholder = "nom@exemple.com")
            BigButton(t("get_code"), Modifier.fillMaxWidth(), enabled = !busy && email.contains("@")) {
                run { val r = Api.call("/api/auth/email", json("email" to email)); code = r.str("dev"); sent = true }
            }
        } else {
            Text(t("code_sent", email), color = C.muted)
            Field(t("code"), code, { code = it.filter(Char::isDigit).take(6) }, number = true, placeholder = "••••••")
            BigButton(t("login"), Modifier.fillMaxWidth(), enabled = !busy && code.length == 6) {
                run { finish(Api.call("/api/auth/verify", json("email" to email, "code" to code))) }
            }
            TextButton(onClick = { sent = false; code = "" }) { Text(t("change_email")) }
        }
        if (gid.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HorizontalDivider(Modifier.weight(1f)); Text("  " + t("or") + "  ", color = C.muted); HorizontalDivider(Modifier.weight(1f))
            }
            OutlinedButton(onClick = {
                run {
                    val option = GetGoogleIdOption.Builder().setServerClientId(gid).setFilterByAuthorizedAccounts(false).setAutoSelectEnabled(false).build()
                    val res = CredentialManager.create(ctx).getCredential(ctx, GetCredentialRequest.Builder().addCredentialOption(option).build())
                    val cred = res.credential
                    if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                        val idToken = GoogleIdTokenCredential.createFrom(cred.data).idToken
                        finish(Api.call("/api/auth/google", json("idToken" to idToken)))
                    }
                }
            }, enabled = !busy, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("G", color = androidx.compose.ui.graphics.Color(0xFF4285F4), fontWeight = FontWeight.Black, fontSize = 18.sp)
                Spacer(Modifier.width(10.dp))
                Text(t("google_continue"), fontWeight = FontWeight.SemiBold)
            }
        }
        Text(t("legal_note"), fontSize = 12.5.sp, color = C.muted, textAlign = TextAlign.Center)
    }
}

// ---------------------------------------------------------------- profil
@Composable
fun ProfileScreen(first: Boolean, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val me = Prefs.me
    var name by remember { mutableStateOf(me?.str("name") ?: "") }
    var phone by remember { mutableStateOf(me?.str("phone") ?: "") }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBar(t(if (first) "your_profile" else "profile"), if (first) null else onDone)
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (first) Text(t("profile_first"), color = C.muted)
            Field(t("full_name"), name, { name = it }, hint = t("name_hint"))
            Field(t("phone"), phone, { phone = it }, phone = true, hint = t("phone_hint"), placeholder = "6XX XX XX XX")
            BigButton(t(if (first) "continue_btn" else "save"), Modifier.fillMaxWidth(), enabled = !busy && name.trim().length >= 2) {
                busy = true
                scope.launch {
                    try { Prefs.me = Api.call("/api/me/update", json("name" to name.trim(), "phone" to phone.trim())); ctx.toast(ctx.tx("saved")); onDone() }
                    catch (e: Exception) { ctx.toast(ctx.errorText(e)) } finally { busy = false }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- verrou : code secret et empreinte
@Composable
fun LockScreen(activity: MainActivity, onUnlock: () -> Unit, onForgot: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var forgot by remember { mutableStateOf(false) }
    val title = t("pin_enter")
    LaunchedEffect(Unit) { if (Prefs.biometric && activity.biometricAvailable()) activity.askBiometric(title, onUnlock) }
    fun press(d: String) {
        wrong = false
        code = if (d == "⌫") code.dropLast(1) else (code + d).take(4)
        if (code.length == 4) { if (sha("otop:$code") == Prefs.pin) onUnlock() else { wrong = true; code = "" } }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(top = 70.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Image(painterResource(R.drawable.logo), contentDescription = null, modifier = Modifier.size(80.dp).clip(RoundedCornerShape(18.dp)))
        Text(if (wrong) t("pin_wrong") else title, color = if (wrong) C.bad else C.muted)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(4) { i -> Box(Modifier.size(14.dp).clip(CircleShape).background(if (i < code.length) C.brand else androidx.compose.ui.graphics.Color.Transparent).border(2.dp, C.brand, CircleShape)) }
        }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", if (Prefs.biometric && activity.biometricAvailable()) "☝" else "", "0", "⌫")
        keys.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { k ->
                    Box(
                        Modifier.size(72.dp).clip(CircleShape).then(if (k.isEmpty()) Modifier else Modifier.background(MaterialTheme.colorScheme.surface).border(1.dp, C.line, CircleShape)
                            .clickable { if (k == "☝") activity.askBiometric(title, onUnlock) else press(k) }),
                        contentAlignment = Alignment.Center,
                    ) { Text(k, fontSize = 26.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
        TextButton(onClick = { forgot = true }) { Text(t("pin_forgot")) }
    }
    if (forgot) ConfirmDialog(t("pin_forgot"), t("pin_forgot_sub"), t("logout"), { forgot = false }, onForgot)
}

// ---------------------------------------------------------------- réglages
@Composable
fun SettingsScreen(activity: MainActivity, onBack: () -> Unit, go: (Screen) -> Unit, onLogout: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val me = Prefs.me
    var pinOn by remember { mutableStateOf(Prefs.pin != null) }
    var bio by remember { mutableStateOf(Prefs.biometric) }
    var setPin by remember { mutableStateOf(false) }
    var askLogout by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBar(t("settings"), onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(onClick = { go(Screen.Profile(false)) }) {
                Text(me?.str("name") ?: "", fontWeight = FontWeight.Bold)
                Text(me?.str("email") ?: "", color = C.muted, fontSize = 13.sp)
            }
            Card {
                Text(t("security"), fontWeight = FontWeight.Bold)
                BigButton(if (pinOn) t("pin_disable") else t("pin_enable"), Modifier.fillMaxWidth(), soft = true) {
                    if (pinOn) { Prefs.pin = null; Prefs.biometric = false; pinOn = false; bio = false; ctx.toast(ctx.tx("pin_off")) } else setPin = true
                }
                if (pinOn && activity.biometricAvailable()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t("biometric"), Modifier.weight(1f))
                    Switch(checked = bio, onCheckedChange = { bio = it; Prefs.biometric = it })
                }
            }
            Card {
                Text(t("reminders"), fontWeight = FontWeight.Bold)
                Text(t("reminders_help"), color = C.muted, fontSize = 13.5.sp)
            }
            Card {
                Text(t("about"), fontWeight = FontWeight.Bold)
                Text(t("about_text"), color = C.muted, fontSize = 13.5.sp)
                Note(t("no_money_note"))
            }
            GhostButton(t("logout"), Modifier.fillMaxWidth(), danger = true) { askLogout = true }
        }
    }
    if (setPin) PinSetup({ setPin = false }) { pinOn = true; ctx.toast(ctx.tx("pin_on")) }
    if (askLogout) ConfirmDialog(t("logout"), t("logout_sub"), t("logout"), { askLogout = false }) {
        scope.launch { runCatching { Api.call("/api/logout") }; onLogout() }
    }
}

@Composable
private fun PinSetup(onDismiss: () -> Unit, onDone: () -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var v by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("pin_choose") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(t("pin_enable")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t(msg))
                OutlinedTextField(value = v, onValueChange = { v = it.filter(Char::isDigit).take(4) }, singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
            }
        },
        confirmButton = {
            TextButton(enabled = v.length == 4, onClick = {
                when {
                    first == null -> { first = v; v = ""; msg = "pin_again" }
                    first != v -> { first = null; v = ""; msg = "pin_mismatch" }
                    else -> { Prefs.pin = sha("otop:$v"); onDismiss(); onDone() }
                }
            }) { Text(t("confirm")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("cancel")) } })
}

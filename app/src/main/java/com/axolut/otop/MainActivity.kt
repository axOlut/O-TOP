package com.axolut.otop

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.axolut.otop.data.Api
import com.axolut.otop.data.Prefs
import com.axolut.otop.ui.*
import com.axolut.otop.work.Reminders

/** Écrans de l'application (navigation simple, sans bibliothèque : plus léger). */
sealed class Screen {
    data object Home : Screen()
    data object Create : Screen()
    data class Join(val code: String?) : Screen()
    data class Tontine(val id: String) : Screen()
    data class Profile(val first: Boolean) : Screen()
    data object Settings : Screen()
}

class MainActivity : FragmentActivity() {
    private val link = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Prefs.init(this)
        Api.init(this)
        Reminders.schedule(this)
        link.value = joinCode(intent)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent { OtopTheme { Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { App() } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        joinCode(intent)?.let { link.value = it }
    }

    /** Lien d'invitation https://otop.axolut.net/#/join/CODE → code. */
    private fun joinCode(i: Intent?): String? {
        val s = i?.data?.toString() ?: return null
        return Regex("join/([A-Za-z0-9]{6})").find(s)?.groupValues?.get(1)?.uppercase()
    }

    fun biometricAvailable(): Boolean =
        BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS

    fun askBiometric(title: String, onOk: () -> Unit) {
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { onOk() }
        })
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(title).setNegativeButtonText(tx("cancel")).setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK).build())
    }

    @Composable
    private fun App() {
        var signedIn by remember { mutableStateOf(Prefs.token != null) }
        var unlocked by remember { mutableStateOf(Prefs.pin == null) }
        val stack = remember { mutableStateListOf<Screen>(Screen.Home) }
        val go: (Screen) -> Unit = { stack.add(it) }
        val back: () -> Unit = { if (stack.size > 1) stack.removeAt(stack.lastIndex) else finish() }
        val pending = link.value
        LaunchedEffect(pending, signedIn) {
            if (pending != null) {
                if (signedIn) { stack.add(Screen.Join(pending)); link.value = null } else Prefs.pendingJoin = pending
            }
        }
        if (!signedIn) {
            LoginScreen(onSignedIn = { first ->
                signedIn = true
                stack.clear(); stack.add(Screen.Home)
                val j = Prefs.pendingJoin
                if (first) stack.add(Screen.Profile(true)) else if (j != null) stack.add(Screen.Join(j))
            })
            return
        }
        if (!unlocked) { LockScreen(this, onUnlock = { unlocked = true }, onForgot = { Prefs.pin = null; logout(); signedIn = false }); return }
        BackHandler(enabled = stack.size > 1) { back() }
        val onAuthLost = { signedIn = false }
        when (val s = stack.last()) {
            Screen.Home -> HomeScreen(go, onAuthLost)
            Screen.Create -> CreateScreen(back) { id -> stack.removeAt(stack.lastIndex); go(Screen.Tontine(id)) }
            is Screen.Join -> JoinScreen(s.code, back) { id -> Prefs.pendingJoin = null; stack.removeAt(stack.lastIndex); go(Screen.Tontine(id)) }
            is Screen.Tontine -> TontineScreen(s.id, back, onAuthLost)
            is Screen.Profile -> ProfileScreen(s.first) {
                stack.removeAt(stack.lastIndex)
                Prefs.pendingJoin?.let { go(Screen.Join(it)) }
            }
            Screen.Settings -> SettingsScreen(this, back, go, onLogout = { logout(); signedIn = false })
        }
    }

    private fun logout() {
        Prefs.token = null
        Prefs.me = null
        Api.clearCache()
    }
}

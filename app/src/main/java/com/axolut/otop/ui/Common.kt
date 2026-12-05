package com.axolut.otop.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.axolut.otop.data.ApiError
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// ---------------------------------------------------------------- couleurs de la marque
object C {
    val brand @Composable get() = if (isSystemInDarkTheme()) Color(0xFF3FB59D) else Color(0xFF126B5D)
    val brandSoft @Composable get() = if (isSystemInDarkTheme()) Color(0xFF173A33) else Color(0xFFE3F1ED)
    val gold @Composable get() = if (isSystemInDarkTheme()) Color(0xFFE9B44C) else Color(0xFFC98A0B)
    val goldSoft @Composable get() = if (isSystemInDarkTheme()) Color(0xFF3A2F17) else Color(0xFFFBF1DA)
    val ok @Composable get() = if (isSystemInDarkTheme()) Color(0xFF4FCB86) else Color(0xFF13804A)
    val okSoft @Composable get() = if (isSystemInDarkTheme()) Color(0xFF173426) else Color(0xFFE2F4EA)
    val warn @Composable get() = if (isSystemInDarkTheme()) Color(0xFFF0A15C) else Color(0xFFB4540A)
    val warnSoft @Composable get() = if (isSystemInDarkTheme()) Color(0xFF3B2716) else Color(0xFFFCEBDD)
    val bad @Composable get() = if (isSystemInDarkTheme()) Color(0xFFF07A72) else Color(0xFFC2362F)
    val badSoft @Composable get() = if (isSystemInDarkTheme()) Color(0xFF3D1D1B) else Color(0xFFFBE4E2)
    val muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val line @Composable get() = MaterialTheme.colorScheme.outlineVariant
}

@Composable
fun OtopTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(
        primary = Color(0xFF3FB59D), onPrimary = Color(0xFF00201A), primaryContainer = Color(0xFF173A33), onPrimaryContainer = Color(0xFFB6EFE0),
        background = Color(0xFF0E1715), surface = Color(0xFF16221F), surfaceVariant = Color(0xFF1D2B27), onSurfaceVariant = Color(0xFF9AAEA8),
        outlineVariant = Color(0xFF26352F), onBackground = Color(0xFFE8F1EE), onSurface = Color(0xFFE8F1EE), surfaceContainerLow = Color(0xFF16221F),
        surfaceContainer = Color(0xFF16221F), surfaceContainerHigh = Color(0xFF1B2925),
    ) else lightColorScheme(
        primary = Color(0xFF126B5D), onPrimary = Color.White, primaryContainer = Color(0xFFE3F1ED), onPrimaryContainer = Color(0xFF0B3F37),
        background = Color(0xFFF3F6F5), surface = Color.White, surfaceVariant = Color(0xFFEAF0EE), onSurfaceVariant = Color(0xFF5B6D68),
        outlineVariant = Color(0xFFDCE5E2), onBackground = Color(0xFF13231F), onSurface = Color(0xFF13231F), surfaceContainerLow = Color.White,
        surfaceContainer = Color.White, surfaceContainerHigh = Color.White,
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

// ---------------------------------------------------------------- textes
/** Texte par son nom (pour les noms composés : « role_ » + rôle, « st_ » + état…). */
@SuppressLint("DiscouragedApi")
fun Context.tx(key: String, vararg a: Any): String {
    val id = resources.getIdentifier(key, "string", packageName)
    if (id == 0) return key
    return if (a.isEmpty()) getString(id) else getString(id, *a.map { it.toString() }.toTypedArray())
}

@Composable
fun t(key: String, vararg a: Any): String = LocalContext.current.tx(key, *a)

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
fun Context.errorText(e: Throwable): String {
    val code = (e as? ApiError)?.code ?: "network"
    val m = tx("e_$code")
    return if (m == "e_$code") tx("e_generic") else m
}

// ---------------------------------------------------------------- formats
fun Context.lang(): String = resources.configuration.locales[0].language.let { if (it == "en") "en" else "fr" }
fun money(n: Int): String = NumberFormat.getIntegerInstance(Locale.FRANCE).format(n).replace(' ', ' ').replace(' ', ' ') + " F"
private val douala: TimeZone = TimeZone.getTimeZone("Africa/Douala")
private fun fmt(p: String, l: String) = SimpleDateFormat(p, if (l == "en") Locale.UK else Locale.FRANCE).apply { timeZone = douala }
fun Context.dateLong(ymd: String): String = runCatching { fmt("EEEE d MMMM", lang()).format(fmt("yyyy-MM-dd", "fr").parse(ymd)!!) }.getOrDefault(ymd)
fun Context.dateShort(ymd: String): String = runCatching { fmt("EEE d MMM", lang()).format(fmt("yyyy-MM-dd", "fr").parse(ymd)!!) }.getOrDefault(ymd)
fun Context.dateFull(ymd: String): String = runCatching { fmt("d MMMM yyyy", lang()).format(fmt("yyyy-MM-dd", "fr").parse(ymd)!!) }.getOrDefault(ymd)
fun Context.dateTs(ts: Long): String = fmt("d MMMM yyyy", lang()).format(Date(ts))
fun Context.timeTs(ts: Long): String = fmt("d MMM, HH:mm", lang()).format(Date(ts))
fun today(): String = fmt("yyyy-MM-dd", "fr").format(Date())
fun daysTo(ymd: String): Int = runCatching {
    val f = fmt("yyyy-MM-dd", "fr")
    ((f.parse(ymd)!!.time - f.parse(today())!!.time) / 86400000L).toInt()
}.getOrDefault(0)

// ---------------------------------------------------------------- partage
fun Context.shareText(text: String) {
    runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
}
fun Context.openUrl(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
fun Context.dial(ussd: String) { runCatching { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(ussd)))) } }
fun Context.copy(text: String) {
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(android.content.ClipData.newPlainText("O'TOP", text))
    toast(tx("copied"))
}
/** Relance WhatsApp (numéro camerounais à 9 chiffres complété par 237), sinon partage classique. */
fun Context.whatsapp(phone: String, text: String) {
    val d = phone.filter { it.isDigit() }
    val intl = if (d.length == 9) "237$d" else d
    if (intl.isNotEmpty()) openUrl("https://wa.me/$intl?text=" + Uri.encode(text)) else shareText(text)
}

// ---------------------------------------------------------------- éléments communs
@Composable
fun TopBar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).statusBarsPadding().padding(horizontal = 6.dp, vertical = 4.dp).height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = t("back")) }
        else Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 19.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}

@Composable
fun Card(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surface, border: Color = C.line, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(color).border(1.dp, border, shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content,
    )
}

@Composable
fun Tag(text: String, bg: Color = C.brandSoft, fg: Color = C.brand) {
    Text(text, color = fg, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 9.dp, vertical = 3.dp))
}

@Composable
fun BigButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, soft: Boolean = false, color: Color? = null, textColor: Color? = null, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(12.dp), modifier = modifier.heightIn(min = 48.dp),
        colors = if (soft) ButtonDefaults.buttonColors(containerColor = C.brandSoft, contentColor = C.brand)
        else if (color != null) ButtonDefaults.buttonColors(containerColor = color, contentColor = textColor ?: Color.White) else ButtonDefaults.buttonColors(),
    ) { Text(text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp) }
}

@Composable
fun GhostButton(text: String, modifier: Modifier = Modifier, danger: Boolean = false, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, shape = RoundedCornerShape(12.dp), modifier = modifier.heightIn(min = 46.dp)) {
        Text(text, color = if (danger) C.bad else C.brand, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String? = null, placeholder: String? = null,
          number: Boolean = false, phone: Boolean = false, email: Boolean = false, lines: Int = 1) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = value, onValueChange = onChange, label = { Text(label) }, modifier = Modifier.fillMaxWidth(),
            placeholder = placeholder?.let { { Text(it) } }, singleLine = lines == 1, minLines = lines, shape = RoundedCornerShape(11.dp),
            keyboardOptions = KeyboardOptions(keyboardType = when { number -> KeyboardType.Number; phone -> KeyboardType.Phone; email -> KeyboardType.Email; else -> KeyboardType.Text }),
        )
        if (hint != null) Text(hint, fontSize = 12.5.sp, color = C.muted, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
fun KV(items: List<Pair<String, String>>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                row.forEach { (k, v) ->
                    Column(Modifier.weight(1f)) {
                        Text(k, fontSize = 12.5.sp, color = C.muted)
                        Text(v, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun ScoreBadge(score: Int?, count: Int) {
    val (bg, fg) = when {
        score == null -> C.brandSoft to C.brand
        score >= 90 -> C.okSoft to C.ok
        score >= 70 -> C.goldSoft to C.gold
        else -> C.badSoft to C.bad
    }
    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(bg).padding(horizontal = 10.dp, vertical = 5.dp).widthIn(min = 72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (score == null) t("new_label") else "$score %", color = fg, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(if (score == null) t("score") else t("punctuality_n", count), color = fg, fontSize = 11.sp)
    }
}

@Composable
fun Pos(n: Int, color: Color = C.brandSoft, fg: Color = C.brand) {
    Box(Modifier.size(30.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Text(if (n > 0) "$n" else "–", color = fg, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

@Composable
fun Note(text: String) {
    Text(text, fontSize = 13.5.sp, color = C.muted, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(C.brandSoft).padding(10.dp))
}

@Composable
fun Banner(text: String, warn: Boolean = false) {
    Text(text, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(if (warn) C.warnSoft else C.brandSoft).padding(10.dp))
}

@Composable
fun SectionTitle(text: String) { Text(text, fontWeight = FontWeight.SemiBold, color = C.muted, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp)) }

/** Fenêtre du bas, utilisée partout (paiement, détail d'un tour…). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp).navigationBarsPadding().imePadding()
                .verticalScroll(androidx.compose.foundation.rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 18.sp))
            content()
        }
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, ok: String, onDismiss: () -> Unit, onOk: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onOk() }) { Text(ok) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("cancel")) } })
}

@Composable
fun AskText(title: String, hint: String, ok: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(value = v, onValueChange = { v = it }, placeholder = { Text(hint) }, minLines = 2) },
        confirmButton = { TextButton(enabled = v.trim().length >= 3, onClick = { onDismiss(); onOk(v.trim()) }) { Text(ok) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("cancel")) } })
}

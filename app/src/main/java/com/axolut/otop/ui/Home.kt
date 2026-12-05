@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.axolut.otop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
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
import com.axolut.otop.R
import com.axolut.otop.Screen
import com.axolut.otop.data.*
import kotlinx.coroutines.launch
import org.json.JSONObject

// ---------------------------------------------------------------- accueil : mes tontines
@Composable
fun HomeScreen(go: (Screen) -> Unit, onAuthLost: () -> Unit) {
    val ctx = LocalContext.current
    var data by remember { mutableStateOf(Api.cached("home")) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try { data = Api.call("/api/tontines", cache = "home"); data?.optJSONObject("me")?.let { Prefs.me = it } }
        catch (e: ApiError) { if (e.code == "auth") onAuthLost() else failed = data == null }
        loading = false
    }
    val me = data?.optJSONObject("me") ?: Prefs.me
    Column(Modifier.fillMaxSize()) {
        TopBar("O'TOP", null) { IconButton(onClick = { go(Screen.Settings) }) { Icon(Icons.Filled.Settings, contentDescription = t("settings")) } }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t("hello"), color = C.muted)
                        Text(me?.str("name") ?: "", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                    ScoreBadge(me?.intOrNull("score"), me?.optInt("count") ?: 0)
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton("+ " + t("create"), Modifier.weight(1f)) { go(Screen.Create) }
                    BigButton(t("join"), Modifier.weight(1f), soft = true) { go(Screen.Join(null)) }
                }
            }
            if (Api.offline) item { Banner(t("offline")) }
            val list = data?.arr("tontines") ?: emptyList()
            if (data == null && loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (failed) item { Text(t("e_network"), color = C.muted) }
            if (data != null && list.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Image(painterResource(R.drawable.logo), contentDescription = null, modifier = Modifier.size(110.dp).clip(RoundedCornerShape(16.dp)))
                    Text(t("no_tontine"), color = C.muted, textAlign = TextAlign.Center)
                }
            }
            items(list, key = { it.str("id") }) { TontineCard(it) { go(Screen.Tontine(it.str("id"))) } }
        }
    }
}

@Composable
private fun TontineCard(x: JSONObject, onClick: () -> Unit) {
    val ctx = LocalContext.current
    Card(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(x.str("name"), fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Text(money(x.optInt("amount")), color = C.brand, fontWeight = FontWeight.Bold)
        }
        Text("${ctx.tx("freq_" + x.str("freq"))} · ${ctx.tx("members_n", x.optInt("members"))} · ${ctx.tx("role_" + x.str("role"))}", color = C.muted, fontSize = 13.5.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                x.str("memberStatus") == "pending" -> Tag(t("waiting_admission"), C.warnSoft, C.warn)
                x.str("status") == "open" -> Tag(t("recruiting", x.optInt("members"), x.optInt("size")))
                x.str("status") == "active" -> {
                    val rd = x.str("roundDate"); val d = daysTo(rd)
                    Text("${t("round_n", x.optInt("round") + 1)} · ${if (d == 0) t("today") else if (d > 0) t("in_days", d) else ctx.dateShort(rd)}", fontSize = 14.sp)
                    val turn = x.str("myTurn")
                    when (x.str("myPayment")) {
                        "confirmed" -> Tag(t("paid"), C.okSoft, C.ok)
                        "declared" -> Tag(t("declared"))
                        else -> if (turn == rd) Tag(t("your_turn"), C.goldSoft, C.gold) else Tag(t("to_pay"), C.warnSoft, C.warn)
                    }
                    if (turn.isNotEmpty() && turn > today()) Text(t("your_turn_on", ctx.dateShort(turn)), color = C.muted, fontSize = 14.sp)
                }
                else -> Tag(t("finished"))
            }
        }
    }
}

// ---------------------------------------------------------------- créer une tontine
@Composable
fun CreateScreen(onBack: () -> Unit, onCreated: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var freq by remember { mutableStateOf("weekly") }
    var start by remember { mutableStateOf(today()) }
    var size by remember { mutableStateOf("10") }
    var order by remember { mutableStateOf("draw") }
    var penalty by remember { mutableStateOf("0") }
    var grace by remember { mutableStateOf("0") }
    var solidarity by remember { mutableStateOf("0") }
    var whatsapp by remember { mutableStateOf("") }
    var momo by remember { mutableStateOf(Prefs.me?.str("phone") ?: "") }
    var rules by remember { mutableStateOf(ctx.tx("rules_default")) }
    var busy by remember { mutableStateOf(false) }
    var pickDate by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBar(t("create"), onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle(t("sec_basics"))
            Field(t("t_name"), name, { name = it }, placeholder = t("name_ph"))
            Field(t("amount"), amount, { amount = it.filter(Char::isDigit) }, number = true, hint = t("amount_hint"), placeholder = "10000")
            Choice(t("frequency"), listOf("weekly", "biweekly", "monthly").map { it to ctx.tx("freq_$it") }, freq) { freq = it }
            OutlinedButton(onClick = { pickDate = true }, shape = RoundedCornerShape(11.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text("${t("start")} : ${ctx.dateFull(start)}", modifier = Modifier.weight(1f))
            }
            Field(t("size"), size, { size = it.filter(Char::isDigit).take(3) }, number = true)
            Choice(t("order"), listOf("draw" to ctx.tx("order_draw"), "fixed" to ctx.tx("order_fixed")), order) { order = it }
            SectionTitle(t("sec_rules"))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(t("penalty"), penalty, { penalty = it.filter(Char::isDigit) }, Modifier.weight(1f), number = true, hint = t("penalty_hint"))
                Field(t("grace"), grace, { grace = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f), number = true, hint = t("grace_hint"))
            }
            Field(t("solidarity"), solidarity, { solidarity = it.filter(Char::isDigit) }, number = true, hint = t("solidarity_hint"))
            Field(t("rules"), rules, { rules = it }, lines = 6, hint = t("rules_hint"))
            SectionTitle(t("sec_contact"))
            Field(t("momo_mine"), momo, { momo = it }, phone = true, hint = t("momo_hint"), placeholder = "6XX XX XX XX")
            Field(t("whatsapp"), whatsapp, { whatsapp = it.trim() }, placeholder = "https://chat.whatsapp.com/…")
            Note(t("no_money_note"))
            BigButton(t("create_btn"), Modifier.fillMaxWidth(), enabled = !busy && name.trim().length >= 2 && (amount.toIntOrNull() ?: 0) >= 100 && (size.toIntOrNull() ?: 0) >= 2) {
                busy = true
                scope.launch {
                    try {
                        val r = Api.call("/api/tontine/create", json("name" to name.trim(), "amount" to amount.toInt(), "freq" to freq, "start" to start, "size" to size.toInt(),
                            "order_mode" to order, "penalty" to (penalty.toIntOrNull() ?: 0), "grace" to (grace.toIntOrNull() ?: 0), "solidarity" to (solidarity.toIntOrNull() ?: 0),
                            "whatsapp" to whatsapp, "rules" to rules, "momo" to momo))
                        ctx.toast(ctx.tx("created")); onCreated(r.getString("id"))
                    } catch (e: Exception) { ctx.toast(ctx.errorText(e)) } finally { busy = false }
                }
            }
        }
    }
    if (pickDate) DatePick(start, { pickDate = false }) { start = it }
}

@Composable
fun Choice(label: String, options: List<Pair<String, String>>, value: String, onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (k, l) -> FilterChip(selected = value == k, onClick = { onPick(k) }, label = { Text(l) }) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DatePick(value: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
    val st = rememberDatePickerState(initialSelectedDateMillis = runCatching { f.parse(value)!!.time }.getOrNull())
    DatePickerDialog(onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { st.selectedDateMillis?.let { onPick(f.format(java.util.Date(it))) }; onDismiss() }) { Text(t("confirm")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("cancel")) } }) { DatePicker(st) }
}

// ---------------------------------------------------------------- rejoindre
@Composable
fun JoinScreen(code0: String?, onBack: () -> Unit, onJoined: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf(code0 ?: "") }
    var p by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var accept by remember { mutableStateOf(false) }
    var guarantor by remember { mutableStateOf("") }
    var momo by remember { mutableStateOf(Prefs.me?.str("phone") ?: "") }
    fun look() {
        busy = true
        scope.launch {
            try {
                val r = Api.call("/api/tontine/preview", json("code" to code.trim().uppercase()))
                if (r.str("already").isNotEmpty()) onJoined(r.str("id")) else p = r
            } catch (e: Exception) { ctx.toast(ctx.errorText(e)) } finally { busy = false }
        }
    }
    LaunchedEffect(Unit) { if (code.length == 6) look() }
    Column(Modifier.fillMaxSize()) {
        TopBar(t("join"), onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).imePadding().padding(16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(t("join_help"), color = C.muted)
            Field(t("invite_code"), code, { code = it.uppercase().filter(Char::isLetterOrDigit).take(6) }, placeholder = "ABC123")
            BigButton(t("see_tontine"), Modifier.fillMaxWidth(), enabled = !busy && code.length == 6) { look() }
            p?.let { x ->
                Card {
                    Text(x.str("name"), fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    KV(listOfNotNull(t("amount") to money(x.optInt("amount")), t("frequency") to ctx.tx("freq_" + x.str("freq")), t("start") to ctx.dateFull(x.str("start")),
                        t("members") to "${x.arr("members").size} / ${x.optInt("size")}", if (x.optInt("penalty") > 0) t("penalty") to money(x.optInt("penalty")) else null,
                        if (x.optInt("solidarity") > 0) t("solidarity") to money(x.optInt("solidarity")) else null))
                    SectionTitle(t("members"))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        x.arr("members").forEach { m -> AssistChip(onClick = {}, label = { Text(m.str("name") + (m.intOrNull("score")?.let { " · $it %" } ?: "")) }) }
                    }
                    SectionTitle(t("rules"))
                    Text(x.str("rules").ifEmpty { t("no_rules") }, fontSize = 14.5.sp, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.background).padding(10.dp))
                    Choice(t("guarantor"), listOf("" to ctx.tx("no_guarantor")) + x.arr("members").map { it.str("id") to it.str("name") }, guarantor) { guarantor = it }
                    Text(t("guarantor_hint"), fontSize = 12.5.sp, color = C.muted)
                    Field(t("momo_mine"), momo, { momo = it }, phone = true, hint = t("momo_hint"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = accept, onCheckedChange = { accept = it })
                        Text(t("accept_rules"), fontSize = 15.sp)
                    }
                    BigButton(t("ask_join"), Modifier.fillMaxWidth(), enabled = !busy && accept) {
                        busy = true
                        scope.launch {
                            try {
                                val r = Api.call("/api/tontine/join", json("code" to code, "rules" to true, "guarantor" to guarantor, "momo" to momo))
                                ctx.toast(ctx.tx("join_sent")); onJoined(r.getString("id"))
                            } catch (e: Exception) { ctx.toast(ctx.errorText(e)) } finally { busy = false }
                        }
                    }
                }
            }
        }
    }
}

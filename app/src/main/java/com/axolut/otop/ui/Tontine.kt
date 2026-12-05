@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.axolut.otop.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.axolut.otop.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Ce que l'écran d'une tontine affiche, lu dans la réponse du serveur. */
class TView(val j: JSONObject) {
    val t: JSONObject = j.getJSONObject("tontine")
    val me: JSONObject = j.getJSONObject("me")
    val members = j.arr("members")
    val rounds = j.arr("rounds")
    val payments = j.arr("payments")
    val votes = j.arr("votes")
    val solidarity: JSONObject = j.optJSONObject("solidarity") ?: JSONObject()
    val current: Int = j.optInt("current", 0)
    val id: String = t.str("id")
    val meId: String = me.str("id")
    val role: String = me.str("role")
    val active = me.str("status") == "active"
    fun m(id: String): JSONObject = members.firstOrNull { it.str("id") == id } ?: JSONObject().put("name", "?")
    fun name(id: String) = m(id).str("name")
    val bureau get() = active && role in listOf("president", "tresorier", "secretaire")
    val president get() = active && role == "president"
    val treasury get() = active && role in listOf("president", "tresorier")
    val secretary get() = active && role in listOf("president", "secretaire")
}

@Composable
fun TontineScreen(id: String, onBack: () -> Unit, onAuthLost: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var v by remember { mutableStateOf(Api.cached("t.$id")?.let { runCatching { TView(it) }.getOrNull() }) }
    var tab by rememberSaveable { mutableStateOf("rounds") }
    var sheetOpen by remember { mutableStateOf(false) }
    suspend fun load() {
        try { v = TView(Api.call("/api/tontine/get", json("id" to id), cache = "t.$id")) }
        catch (e: ApiError) { if (e.code == "auth") onAuthLost() else if (e.code == "not_member" || e.code == "not_found") onBack() else if (v == null) ctx.toast(ctx.errorText(e)) }
    }
    val reload: () -> Unit = { scope.launch { load() } }
    // Temps réel : on recharge toutes les 20 secondes tant que l'écran est ouvert
    LaunchedEffect(id) { while (true) { load(); delay(20000) } }
    val x = v
    Column(Modifier.fillMaxSize()) {
        TopBar(x?.t?.str("name") ?: "…", onBack) {
            val wa = x?.t?.str("whatsapp") ?: ""
            if (wa.isNotEmpty()) TextButton(onClick = { ctx.openUrl(wa) }) { Text("WhatsApp", color = Color(0xFF1FAF54), fontWeight = FontWeight.Bold) }
        }
        if (x == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return@Column }
        val openVotes = x.votes.count { it.str("status") == "open" && it.isNull("mine") }
        val tabs = listOf("rounds" to t("tab_rounds"), "members" to t("tab_members"), "votes" to t("tab_votes") + if (openVotes > 0) " ($openVotes)" else "", "journal" to t("tab_journal"), "more" to t("tab_more"))
        ScrollableTabRow(selectedTabIndex = tabs.indexOfFirst { it.first == tab }.coerceAtLeast(0), edgePadding = 12.dp, containerColor = MaterialTheme.colorScheme.background, divider = {}) {
            tabs.forEach { (k, l) -> Tab(selected = tab == k, onClick = { tab = k }, text = { Text(l, fontWeight = FontWeight.SemiBold) }) }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            if (Api.offline) { Spacer(Modifier.height(8.dp)); Banner(t("offline")) }
            if (x.me.str("status") == "pending") { Spacer(Modifier.height(8.dp)); Banner(t("pending_banner"), warn = true) }
            when (tab) {
                "rounds" -> RoundsTab(x, reload)
                "members" -> MembersTab(x, reload) { tab = "votes" }
                "votes" -> VotesTab(x, reload)
                "journal" -> JournalTab(x)
                else -> MoreTab(x, reload, onBack)
            }
        }
    }
}

/** Lance une action serveur, affiche l'erreur éventuelle, puis recharge la tontine. */
fun act(ctx: Context, scope: kotlinx.coroutines.CoroutineScope, reload: () -> Unit, ok: String? = null, block: suspend () -> Unit) {
    scope.launch {
        try { block(); ok?.let { ctx.toast(it) }; reload() } catch (e: Exception) { ctx.toast(ctx.errorText(e)) }
    }
}

// ---------------------------------------------------------------- onglet Tours
@Composable
private fun RoundsTab(x: TView, reload: () -> Unit) {
    val ctx = LocalContext.current
    var detail by remember { mutableStateOf<JSONObject?>(null) }
    var pay by remember { mutableStateOf<JSONObject?>(null) }
    LazyColumn(contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (x.t.str("status") == "open") {
            item { RecruitCard(x, reload) }
            return@LazyColumn
        }
        x.rounds.getOrNull(x.current)?.let { r -> item { RoundCard(x, r, onDetail = { detail = r }, onPay = { pay = r }) } }
        val due = x.rounds.filter { it.optInt("k") <= x.current && it.arr("rows").any { row -> row.str("member") == x.meId && row.str("status") == "unpaid" } }
        if (due.size > 1) item { Banner(t("you_owe_rounds", due.size), warn = true) }
        item { SectionTitle(t("calendar")) }
        items(x.rounds, key = { it.optInt("k") }) { r ->
            val k = r.optInt("k")
            val mine = r.str("beneficiary") == x.meId
            val (bg, fg) = when { k < x.current -> C.okSoft to C.ok; k == x.current -> C.brand to Color.White; else -> C.line to MaterialTheme.colorScheme.onSurface }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface)
                    .border(if (k == x.current) 1.5.dp else 1.dp, if (k == x.current) C.brand else C.line, RoundedCornerShape(12.dp)).clickable { detail = r }.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(if (mine) Modifier.border(2.dp, C.gold, RoundedCornerShape(50)) else Modifier) { Pos(k + 1, bg, fg) }
                Column(Modifier.weight(1f)) {
                    Text(x.name(r.str("beneficiary")) + if (mine) " (${t("you")})" else "", fontWeight = FontWeight.SemiBold)
                    Text(ctx.dateShort(r.str("date")), color = C.muted, fontSize = 13.sp)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(money(r.optInt("received")), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("/ " + money(r.optInt("expected")), color = C.muted, fontSize = 12.sp)
                }
            }
        }
    }
    detail?.let { RoundSheet(x, it, reload, { detail = null }) }
    pay?.let { PaySheet(x, it, reload) { pay = null } }
}

@Composable
private fun RoundCard(x: TView, r: JSONObject, onDetail: () -> Unit, onPay: () -> Unit) {
    val ctx = LocalContext.current
    val ben = x.m(r.str("beneficiary"))
    val iAmBen = r.str("beneficiary") == x.meId
    val mine = r.arr("rows").firstOrNull { it.str("member") == x.meId }
    val pct = if (r.optInt("expected") > 0) r.optInt("received").toFloat() / r.optInt("expected") else 0f
    val d = daysTo(r.str("date"))
    Card(color = if (iAmBen) C.goldSoft else MaterialTheme.colorScheme.surface, border = if (iAmBen) C.gold else C.line) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Tag(t("round_n", r.optInt("k") + 1))
            Text(ctx.dateLong(r.str("date")) + " · " + when { d == 0 -> t("today"); d > 0 -> t("in_days", d); else -> t("days_ago", -d) }, color = C.muted, fontSize = 14.sp)
        }
        Text(t("beneficiary"), color = C.muted, fontSize = 13.sp)
        Text(if (iAmBen) t("you_receive") else ben.str("name"), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        if (r.str("beneficiaryStatus") == "excluded") Tag(t("excluded"), C.warnSoft, C.warn)
        LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)), trackColor = C.line)
        Row {
            Text("${money(r.optInt("received"))} ${t("received")}", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("${t("expected")} ${money(r.optInt("expected"))}", color = C.muted)
        }
        if (mine != null && x.active) {
            if (mine.str("status") == "unpaid") BigButton(t("pay_my_share", money(x.t.optInt("amount"))), Modifier.fillMaxWidth(), onClick = onPay)
            else {
                val st = mine.str("status")
                Text(t("my_status_$st"), fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp,
                    color = when (st) { "confirmed" -> C.ok; "contested" -> C.warn; else -> MaterialTheme.colorScheme.onSurface },
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(when (st) { "confirmed" -> C.okSoft; "contested" -> C.warnSoft; else -> C.brandSoft }).padding(10.dp))
            }
        }
        GhostButton(t("see_detail"), Modifier.fillMaxWidth(), onClick = onDetail)
    }
}

@Composable
private fun RecruitCard(x: TView, reload: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val actives = x.members.filter { it.str("status") == "active" }
    var order by remember(actives.map { it.str("id") }) { mutableStateOf(actives.sortedBy { it.optInt("position").let { p -> if (p > 0) p else 999 } }) }
    var ask by remember { mutableStateOf(false) }
    Card {
        Text(t("recruiting_title"), fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Text(t("recruiting_sub", actives.size, x.t.optInt("size")), color = C.muted)
        InviteBox(x)
        if (x.president) {
            if (x.t.str("orderMode") == "fixed") {
                Text(t("order_fixed"), fontWeight = FontWeight.Bold)
                order.forEachIndexed { i, m ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Pos(i + 1); Text(m.str("name"), Modifier.weight(1f))
                        if (i > 0) TextButton(onClick = { order = order.toMutableList().also { l -> val a = l[i]; l[i] = l[i - 1]; l[i - 1] = a } }) { Text("↑") }
                    }
                }
                BigButton(t("save_order"), Modifier.fillMaxWidth(), soft = true) {
                    act(ctx, scope, reload, ctx.tx("saved")) { Api.call("/api/tontine/order", json("id" to x.id, "order" to JSONArray(order.map { it.str("id") }))) }
                }
            } else Text(t("draw_help"), color = C.muted, fontSize = 14.sp)
            BigButton(if (x.t.str("orderMode") == "draw") t("start_draw") else t("start"), Modifier.fillMaxWidth()) { ask = true }
        } else Text(t("wait_start"), color = C.muted, fontSize = 14.sp)
    }
    if (ask) ConfirmDialog(t("start_q"), t("start_q_sub", actives.size), t("start"), { ask = false }) {
        act(ctx, scope, reload, ctx.tx("started")) {
            if (x.t.str("orderMode") == "fixed") Api.call("/api/tontine/order", json("id" to x.id, "order" to JSONArray(order.map { it.str("id") })))
            Api.call("/api/tontine/start", json("id" to x.id))
        }
    }
}

@Composable
fun InviteBox(x: TView) {
    val ctx = LocalContext.current
    val code = x.t.str("code")
    val text = ctx.tx("invite_text", x.t.str("name"), money(x.t.optInt("amount")), ctx.tx("freq_" + x.t.str("freq")).lowercase(), code, "${Config.WEB}/#/join/$code")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.brandSoft).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(t("invite_code"), fontSize = 13.sp, color = C.muted)
        Text(code, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, color = C.brand, letterSpacing = 6.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton(t("invite_share"), Modifier.weight(1f)) { ctx.shareText(text) }
            BigButton(t("copy"), Modifier.weight(1f), soft = true) { ctx.copy(code) }
        }
    }
}

// ---------------------------------------------------------------- détail d'un tour
@Composable
private fun RoundSheet(x: TView, r: JSONObject, reload: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val k = r.optInt("k")
    val ben = x.m(r.str("beneficiary"))
    var proof by remember { mutableStateOf<String?>(null) }
    var reject by remember { mutableStateOf<JSONObject?>(null) }
    var contest by remember { mutableStateOf<JSONObject?>(null) }
    var record by remember { mutableStateOf<JSONObject?>(null) }
    var seance by remember { mutableStateOf(false) }
    val canConfirm = x.treasury || r.str("beneficiary") == x.meId
    Sheet(t("round_n", k + 1) + " · " + ctx.dateShort(r.str("date")), onDismiss) {
        Text(t("beneficiary") + " : " + ben.str("name") + (ben.str("momo").takeIf { it.isNotEmpty() }?.let { " · ${t("momo_short")} $it" } ?: ""))
        Text(t("deadline_on", ctx.timeTs(r.optLong("deadline") - 60000)), color = C.muted, fontSize = 13.sp)
        r.arr("rows").forEach { row ->
            val m = x.m(row.str("member"))
            val p = x.payments.lastOrNull { it.str("kind") == "cot" && it.optInt("round", -1) == k && it.str("member_id") == row.str("member") && it.str("status") != "rejected" }
            val st = row.str("status")
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(m.str("name") + if (m.str("id") == x.meId) " (${t("you")})" else "", fontWeight = FontWeight.SemiBold)
                Text(t("st_$st") + (if (row.optBoolean("late")) " · ${t("late")}" else "") + (row.optLong("at").takeIf { it > 0 }?.let { " · " + ctx.timeTs(it) } ?: ""),
                    fontSize = 13.sp, color = when (st) { "confirmed" -> C.ok; "unpaid" -> C.warn; "contested" -> C.bad; else -> C.muted })
                if (p != null && p.str("status") == "contested") Text(t("contested_because", p.str("reason")), fontSize = 13.sp, color = C.bad)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (p != null && p.optBoolean("proof")) AssistChip(onClick = {
                        act(ctx, scope, {}) { proof = Api.call("/api/pay/proof", json("id" to x.id, "paymentId" to p.str("id"))).str("data") }
                    }, label = { Text("📎 " + t("proof")) })
                    if (p != null && p.str("status") in listOf("declared", "contested") && canConfirm && !(p.str("member_id") == x.meId && !m.optBoolean("offline"))) {
                        AssistChip(onClick = { act(ctx, scope, { onDismiss(); reload() }) { val res = Api.call("/api/pay/confirm", json("id" to x.id, "paymentId" to p.str("id"), "ok" to true)); ctx.toast(ctx.tx("confirmed_receipt", res.str("receipt"))) } },
                            label = { Text("✓ " + t("confirm"), color = C.ok) })
                        AssistChip(onClick = { reject = p }, label = { Text("✕ " + t("reject"), color = C.bad) })
                    }
                    if (p != null && p.str("status") == "confirmed") {
                        AssistChip(onClick = { ctx.shareText(receiptText(ctx, x, p)) }, label = { Text("🧾 " + t("receipt")) })
                        if (x.active) AssistChip(onClick = { contest = p }, label = { Text(t("contest")) })
                    }
                    if (st == "unpaid" && x.active) {
                        if (x.bureau && m.optBoolean("offline")) AssistChip(onClick = { record = m }, label = { Text(t("record_payment")) })
                        if (m.str("id") != x.meId) AssistChip(onClick = {
                            ctx.whatsapp(m.str("phone"), ctx.tx("remind_text", m.str("name"), money(x.t.optInt("amount")), x.t.str("name"), ctx.tx("round_n", k + 1), ben.str("name"), ctx.dateShort(r.str("date"))))
                        }, label = { Text(t("remind")) })
                    }
                }
                HorizontalDivider(color = C.line)
            }
        }
        r.optJSONObject("seance")?.let { se ->
            Card(color = C.brandSoft, border = Color.Transparent) {
                Text(t("seance"), fontWeight = FontWeight.Bold)
                if (se.str("place").isNotEmpty()) Text("📍 " + se.str("place"))
                Text(t("present_n", runCatching { JSONArray(se.str("present")).length() }.getOrDefault(0)), fontSize = 14.sp)
                if (se.str("notes").isNotEmpty()) Text(se.str("notes"), fontSize = 14.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (x.secretary) BigButton(t("seance_edit"), Modifier.weight(1f), soft = true) { seance = true }
            BigButton(t("share_minutes"), Modifier.weight(1f), soft = true) { ctx.shareText(minutes(ctx, x, r)) }
        }
    }
    proof?.let { data ->
        val bmp = remember(data) { runCatching { val b = Base64.decode(data.substringAfter(","), Base64.DEFAULT); BitmapFactory.decodeByteArray(b, 0, b.size) }.getOrNull() }
        Sheet(t("proof"), { proof = null }) { bmp?.let { Image(it.asImageBitmap(), contentDescription = t("proof"), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.FillWidth) } }
    }
    reject?.let { p -> AskText(t("reject"), t("reject_reason"), t("reject"), { reject = null }) { why -> act(ctx, scope, { onDismiss(); reload() }, ctx.tx("rejected")) { Api.call("/api/pay/confirm", json("id" to x.id, "paymentId" to p.str("id"), "ok" to false, "reason" to why)) } } }
    contest?.let { p -> AskText(t("contest"), t("contest_ph"), t("contest"), { contest = null }) { why -> act(ctx, scope, { onDismiss(); reload() }, ctx.tx("contested")) { Api.call("/api/pay/contest", json("id" to x.id, "paymentId" to p.str("id"), "reason" to why)) } } }
    record?.let { m -> DeclareSheet(x, r, m, { record = null; onDismiss() }, reload) }
    if (seance) SeanceSheet(x, r, { seance = false; onDismiss() }, reload)
}

fun receiptText(ctx: Context, x: TView, p: JSONObject): String = ctx.tx("receipt_text", p.str("receipt"), x.t.str("name"), x.name(p.str("member_id")), money(p.optInt("amount")),
    if (!p.isNull("round")) ctx.tx("round_n", p.optInt("round") + 1) else ctx.tx("kind_" + p.str("kind")), x.name(p.str("confirmed_by")), ctx.timeTs(p.optLong("confirmed_at")), "${Config.WEB}/#/r/${p.str("receipt")}")

fun minutes(ctx: Context, x: TView, r: JSONObject): String {
    val se = r.optJSONObject("seance")
    val present = se?.let { runCatching { JSONArray(it.str("present")) }.getOrNull() }?.let { a -> (0 until a.length()).map { x.name(a.getString(it)) } } ?: emptyList()
    val rows = r.arr("rows")
    val unpaid = rows.filter { it.str("status") != "confirmed" }.map { x.name(it.str("member")) }
    val late = rows.filter { it.optBoolean("late") }.map { x.name(it.str("member")) }
    return listOfNotNull(
        ctx.tx("min_title", x.t.str("name"), r.optInt("k") + 1), ctx.tx("min_date", ctx.dateLong(r.str("date"))),
        se?.str("place")?.takeIf { it.isNotEmpty() }?.let { ctx.tx("min_place", it) },
        if (present.isNotEmpty()) ctx.tx("min_present", present.size, present.joinToString(", ")) else null,
        ctx.tx("min_ben", x.name(r.str("beneficiary"))), ctx.tx("min_money", money(r.optInt("received")), money(r.optInt("expected"))),
        if (unpaid.isNotEmpty()) ctx.tx("min_unpaid", unpaid.joinToString(", ")) else ctx.tx("min_all_paid"),
        if (late.isNotEmpty()) ctx.tx("min_late", late.joinToString(", ")) else null,
        se?.str("notes")?.takeIf { it.isNotEmpty() }?.let { ctx.tx("min_notes", it) }, "", ctx.tx("min_footer"),
    ).joinToString("\n")
}

// ---------------------------------------------------------------- payer et déclarer
@Composable
private fun PaySheet(x: TView, r: JSONObject, reload: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val ben = x.m(r.str("beneficiary"))
    val num = ben.str("momo").ifEmpty { ben.str("phone") }.filter { !it.isWhitespace() }
    var declare by remember { mutableStateOf(false) }
    Sheet(t("pay_title"), onDismiss) {
        Card(color = C.brandSoft, border = Color.Transparent) {
            KV(listOf(t("to") to ben.str("name"), t("amount") to money(x.t.optInt("amount"))))
            if (num.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${t("momo_short")} ", color = C.muted); Text(num, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { ctx.copy(num) }) { Text(t("copy")) }
            } else Text(t("no_momo"), color = C.muted, fontSize = 13.sp)
        }
        Text(t("pay_help"), color = C.muted, fontSize = 13.5.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Orange Money", Modifier.weight(1f), color = Color(0xFFFF7900)) { if (num.isNotEmpty()) ctx.copy(num); ctx.dial("#150#") }
            BigButton("MTN MoMo", Modifier.weight(1f), color = Color(0xFFFFCB05), textColor = Color(0xFF1B1B1B)) { if (num.isNotEmpty()) ctx.copy(num); ctx.dial("*126#") }
        }
        BigButton(t("i_paid"), Modifier.fillMaxWidth()) { declare = true }
        Note(t("no_money_note"))
    }
    if (declare) DeclareSheet(x, r, x.m(x.meId), { declare = false; onDismiss() }, reload)
}

/** Réduit la photo du reçu (≈ 1000 px, JPEG) : légère à envoyer. */
fun shrinkImage(ctx: Context, uri: Uri): String? = runCatching {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
    var s = 1
    while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 1000) s *= 2
    val b = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) } ?: return null
    val k = minOf(1f, 1000f / maxOf(b.width, b.height))
    val sc = if (k < 1f) Bitmap.createScaledBitmap(b, (b.width * k).toInt(), (b.height * k).toInt(), true) else b
    val out = ByteArrayOutputStream()
    sc.compress(Bitmap.CompressFormat.JPEG, 70, out)
    "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}.getOrNull()

@Composable
private fun ProofPicker(proof: String?, onPicked: (String?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { onPicked(withContext(Dispatchers.IO) { shrinkImage(ctx, uri) }) }
    }
    BigButton("📷 " + t("add_proof"), Modifier.fillMaxWidth(), soft = true) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    proof?.let { data ->
        val bmp = remember(data) { runCatching { val b = Base64.decode(data.substringAfter(","), Base64.DEFAULT); BitmapFactory.decodeByteArray(b, 0, b.size) }.getOrNull() }
        bmp?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.heightIn(max = 180.dp).fillMaxWidth(), contentScale = ContentScale.Fit) }
    }
}

@Composable
private fun DeclareSheet(x: TView, r: JSONObject, m: JSONObject, onDismiss: () -> Unit, reload: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var proof by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Sheet(if (m.str("id") == x.meId) t("i_paid") else t("record_for", m.str("name")), onDismiss) {
        Text(t("declare_help", money(x.t.optInt("amount")), ctx.tx("round_n", r.optInt("k") + 1)), color = C.muted)
        ProofPicker(proof) { proof = it }
        Field(t("note"), note, { note = it }, placeholder = t("note_ph"))
        BigButton(t("declare_btn"), Modifier.fillMaxWidth(), enabled = !busy) {
            busy = true
            act(ctx, scope, { busy = false; onDismiss(); reload() }, ctx.tx("declared_toast")) {
                try { Api.call("/api/pay/declare", json("id" to x.id, "round" to r.optInt("k"), "memberId" to m.str("id"), "proof" to proof, "note" to note)) } finally { busy = false }
            }
        }
    }
}

@Composable
private fun SeanceSheet(x: TView, r: JSONObject, onDismiss: () -> Unit, reload: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val se = r.optJSONObject("seance")
    var place by remember { mutableStateOf(se?.str("place") ?: "") }
    var notes by remember { mutableStateOf(se?.str("notes") ?: "") }
    val present = remember { mutableStateListOf<String>().apply { se?.let { s -> runCatching { JSONArray(s.str("present")) }.getOrNull()?.let { a -> (0 until a.length()).forEach { add(a.getString(it)) } } } } }
    Sheet(t("seance") + " · " + t("round_n", r.optInt("k") + 1), onDismiss) {
        Field(t("place"), place, { place = it }, placeholder = t("place_ph"))
        Text(t("presence"), fontWeight = FontWeight.Bold)
        x.members.filter { it.str("status") == "active" }.forEach { m ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = m.str("id") in present, onCheckedChange = { c -> if (c) present.add(m.str("id")) else present.remove(m.str("id")) })
                Text(m.str("name"))
            }
        }
        Field(t("notes"), notes, { notes = it }, lines = 4)
        BigButton(t("save"), Modifier.fillMaxWidth()) {
            act(ctx, scope, { onDismiss(); reload() }, ctx.tx("saved")) { Api.call("/api/seance/save", json("id" to x.id, "round" to r.optInt("k"), "place" to place, "notes" to notes, "present" to JSONArray(present.toList()))) }
        }
    }
}

// ---------------------------------------------------------------- onglet Membres
@Composable
private fun MembersTab(x: TView, reload: () -> Unit, toVotes: () -> Unit) {
    var open by remember { mutableStateOf<JSONObject?>(null) }
    var add by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(x.members, key = { it.str("id") }) { m ->
            val ctx = LocalContext.current
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).border(1.dp, C.line, RoundedCornerShape(12.dp)).clickable { open = m }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (m.optInt("position") > 0) Pos(m.optInt("position")) else Pos(0, C.line, C.muted)
                Column(Modifier.weight(1f)) {
                    Text(m.str("name") + if (m.str("id") == x.meId) " (${t("you")})" else "", fontWeight = FontWeight.SemiBold)
                    Text(listOfNotNull(ctx.tx("role_" + m.str("role")), if (m.optBoolean("offline")) ctx.tx("offline_member") else null,
                        if (m.str("status") != "active") ctx.tx("ms_" + m.str("status")) else null,
                        if (m.optInt("penaltyDue") > 0) ctx.tx("penalty_due", money(m.optInt("penaltyDue"))) else null).joinToString(" · "), color = C.muted, fontSize = 13.sp)
                }
                if (!m.optBoolean("offline")) ScoreBadge(m.intOrNull("score"), m.optInt("count"))
            }
        }
        if (x.bureau) item { BigButton("+ " + t("add_offline"), Modifier.fillMaxWidth(), soft = true) { add = true } }
        if (x.t.str("status") == "open") item { InviteBox(x) }
    }
    open?.let { MemberSheet(x, it, reload, { open = null }, toVotes) }
    if (add) AddOfflineSheet(x, reload) { add = false }
}

@Composable
private fun MemberSheet(x: TView, m: JSONObject, reload: () -> Unit, onDismiss: () -> Unit, toVotes: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var role by remember { mutableStateOf(m.str("role")) }
    var momo by remember { mutableStateOf(m.str("momo")) }
    var phone by remember { mutableStateOf(m.str("phone")) }
    var swap by remember { mutableStateOf(false) }
    var exclude by remember { mutableStateOf(false) }
    val pos = m.optInt("position")
    Sheet(m.str("name"), onDismiss) {
        KV(listOfNotNull(
            t("role") to ctx.tx("role_" + m.str("role")),
            t("turn") to if (pos > 0) (x.rounds.getOrNull(pos - 1)?.let { "$pos · ${ctx.dateShort(it.str("date"))}" } ?: "$pos") else "–",
            t("score") to if (m.optBoolean("offline")) "–" else m.intOrNull("score")?.let { "$it % (${m.optInt("count")})" } ?: ctx.tx("new_label"),
            t("late_n") to m.optInt("late").toString(),
            if (m.optInt("penaltyDue") > 0) t("penalty_due_k") to money(m.optInt("penaltyDue")) else null,
            if (m.str("guarantor").isNotEmpty()) t("guarantor") to m.str("guarantor") else null,
            if (m.str("momo").isNotEmpty()) t("momo_short") to m.str("momo") else null,
            t("joined") to ctx.dateTs(m.optLong("joined")),
            if (m.optLong("rulesAt") > 0) t("rules_accepted") to ctx.timeTs(m.optLong("rulesAt")) else null,
        ))
        if (x.president && !m.optBoolean("offline") && m.str("status") == "active") {
            Choice(t("role"), listOf("president", "tresorier", "secretaire", "membre").map { it to ctx.tx("role_$it") }, role) { role = it }
            if (role != m.str("role")) BigButton(t("change_role"), Modifier.fillMaxWidth(), soft = true) {
                act(ctx, scope, { onDismiss(); reload() }, ctx.tx("saved")) { Api.call("/api/member/role", json("id" to x.id, "memberId" to m.str("id"), "role" to role)) }
            }
        }
        if (m.str("id") == x.meId || (x.bureau && m.optBoolean("offline"))) {
            Field(t("momo_number"), momo, { momo = it }, phone = true, placeholder = "6XX XX XX XX")
            Field(t("phone"), phone, { phone = it }, phone = true, placeholder = "6XX XX XX XX")
            BigButton(t("save"), Modifier.fillMaxWidth(), soft = true) {
                act(ctx, scope, { onDismiss(); reload() }, ctx.tx("saved")) { Api.call("/api/member/update", json("id" to x.id, "memberId" to m.str("id"), "momo" to momo, "phone" to phone)) }
            }
        }
        if (x.t.str("status") == "active" && m.str("id") != x.meId && pos > 0 && x.active && x.m(x.meId).optInt("position") > 0) GhostButton("⇄ " + t("swap_turn"), Modifier.fillMaxWidth()) { swap = true }
        if (x.bureau && m.str("id") != x.meId && m.str("status") == "active") GhostButton(t("propose_exclusion"), Modifier.fillMaxWidth(), danger = true) { exclude = true }
    }
    if (swap) ConfirmDialog(t("swap_ask"), t("swap_ask_sub", m.str("name"), pos), t("send_request"), { swap = false }) {
        act(ctx, scope, { onDismiss(); toVotes(); reload() }, ctx.tx("vote_created")) { Api.call("/api/vote/create", json("id" to x.id, "kind" to "swap", "with" to m.str("id"))) }
    }
    if (exclude) AskText(t("propose_exclusion"), t("exclude_reason"), t("open_vote"), { exclude = false }) { why ->
        act(ctx, scope, { onDismiss(); toVotes(); reload() }, ctx.tx("vote_created")) { Api.call("/api/vote/create", json("id" to x.id, "kind" to "exclude", "memberId" to m.str("id"), "title" to why)) }
    }
}

@Composable
private fun AddOfflineSheet(x: TView, reload: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var momo by remember { mutableStateOf("") }
    Sheet(t("add_offline"), onDismiss) {
        Text(t("add_offline_help"), color = C.muted, fontSize = 13.5.sp)
        Field(t("full_name"), name, { name = it })
        Field(t("phone"), phone, { phone = it }, phone = true)
        Field(t("momo_number"), momo, { momo = it }, phone = true)
        BigButton(t("add"), Modifier.fillMaxWidth(), enabled = name.trim().length >= 2) {
            act(ctx, scope, { onDismiss(); reload() }, ctx.tx("added")) { Api.call("/api/member/add", json("id" to x.id, "name" to name.trim(), "phone" to phone, "momo" to momo)) }
        }
    }
}

// ---------------------------------------------------------------- onglet Votes
@Composable
private fun VotesTab(x: TView, reload: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var create by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (x.active) item { BigButton("+ " + t("new_vote"), Modifier.fillMaxWidth(), soft = true) { create = true } }
        if (x.votes.isEmpty()) item { Text(t("no_votes"), color = C.muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
        items(x.votes, key = { it.str("id") }) { v ->
            val st = v.str("status")
            val payload = v.optJSONObject("payload") ?: JSONObject()
            val concerned = v.str("kind") in listOf("admit", "exclude") && payload.str("member") == x.meId
            Card(border = if (st == "passed") C.ok else C.line) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Tag(t("vs_$st"), when (st) { "passed" -> C.okSoft; "rejected" -> C.warnSoft; else -> C.brandSoft }, when (st) { "passed" -> C.ok; "rejected" -> C.warn; else -> C.brand }) }
                    Text(ctx.timeTs(v.optLong("created")), color = C.muted, fontSize = 12.5.sp)
                }
                Text(v.str("title"), fontWeight = FontWeight.Bold)
                if (v.str("kind") == "admit") {
                    val p = x.m(payload.str("member"))
                    if (p.str("name") != "?") Text("${t("score")} : ${p.intOrNull("score")?.let { "$it % (${p.optInt("count")})" } ?: t("new_label")}" +
                        (p.str("guarantor").takeIf { it.isNotEmpty() }?.let { " · ${t("guarantor")} : $it" } ?: ""), color = C.muted, fontSize = 13.sp)
                }
                Text(if (v.str("kind") == "swap") t("swap_rule") else t("majority_rule", (v.optInt("voters") - if (v.str("kind") == "free") 0 else 1) / 2 + 1), color = C.muted, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${t("yes")} ${v.optInt("yes")}", color = C.ok, fontWeight = FontWeight.SemiBold)
                    Text("${t("no")} ${v.optInt("no")}", color = C.bad, fontWeight = FontWeight.SemiBold)
                    if (!v.isNull("mine")) Text(t("you_voted", ctx.tx(v.str("mine"))), fontSize = 13.sp, color = C.muted)
                }
                if (st == "open" && v.isNull("mine") && x.active && !concerned) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton(t("yes"), Modifier.weight(1f)) { act(ctx, scope, reload, ctx.tx("voted")) { Api.call("/api/vote/cast", json("id" to x.id, "voteId" to v.str("id"), "choice" to "yes")) } }
                    GhostButton(t("no"), Modifier.weight(1f)) { act(ctx, scope, reload, ctx.tx("voted")) { Api.call("/api/vote/cast", json("id" to x.id, "voteId" to v.str("id"), "choice" to "no")) } }
                }
            }
        }
    }
    if (create) AskText(t("new_vote"), t("vote_ph"), t("open_vote"), { create = false }) { q ->
        act(ctx, scope, reload, ctx.tx("vote_created")) { Api.call("/api/vote/create", json("id" to x.id, "kind" to "free", "title" to q)) }
    }
}

// ---------------------------------------------------------------- onglet Journal
@Composable
private fun JournalTab(x: TView) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val items = remember { mutableStateListOf<JSONObject>() }
    var more by remember { mutableStateOf(false) }
    suspend fun load(before: Long?) {
        runCatching { Api.call("/api/journal", json("id" to x.id, "before" to before), cache = if (before == null) "j.${x.id}" else null) }.onSuccess { r ->
            if (before == null) items.clear()
            items.addAll(r.arr("items")); more = r.arr("items").size >= 60
        }
    }
    LaunchedEffect(x.id) { load(null) }
    LazyColumn(contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
        item { Text(t("journal_help"), color = C.muted, fontSize = 13.5.sp, modifier = Modifier.padding(bottom = 8.dp)) }
        items(items, key = { it.optLong("id") }) { it ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Box(Modifier.padding(top = 5.dp, end = 12.dp).size(10.dp).clip(RoundedCornerShape(50)).background(C.brand))
                Column {
                    Text(ctx.timeTs(it.optLong("at")) + " · " + it.str("actor"), color = C.muted, fontSize = 12.5.sp)
                    Text(journalLine(ctx, it), fontSize = 14.5.sp)
                }
            }
        }
        if (more) item { GhostButton(t("load_more"), Modifier.fillMaxWidth()) { scope.launch { load(items.lastOrNull()?.optLong("id")) } } }
    }
}

fun journalLine(ctx: Context, it: JSONObject): String {
    val d = it.optJSONObject("detail") ?: JSONObject()
    val round = if (d.optInt("round") > 0) " · " + ctx.tx("round_n", d.optInt("round")) else ""
    fun list(k: String) = d.optJSONArray(k)?.let { a -> (0 until a.length()).joinToString(" · ") { a.getString(it) } } ?: ""
    fun changes(): String = d.keys().asSequence().mapNotNull { k ->
        d.optJSONObject(k)?.takeIf { it.has("before") }?.let { c -> "${ctx.tx("f_$k")} : ${c.opt("before") ?: "—"} → ${c.opt("after") ?: "—"}" }
    }.joinToString(" ; ")
    return when (it.str("action")) {
        "create" -> ctx.tx("j_create", d.str("name"), money(d.optInt("amount")))
        "join_request" -> ctx.tx("j_join", d.str("member")) + (d.str("guarantor").takeIf { it.isNotEmpty() }?.let { " · ${ctx.tx("guarantor")} : $it" } ?: "")
        "add_offline" -> ctx.tx("j_add_offline", d.str("member"))
        "role" -> ctx.tx("j_role", d.str("member"), ctx.tx("role_" + d.str("before")), ctx.tx("role_" + d.str("after")))
        "order" -> ctx.tx("j_order", list("order"))
        "draw" -> ctx.tx("j_draw", list("order"))
        "start" -> ctx.tx("j_start", list("order"))
        "declare" -> ctx.tx("j_declare", d.str("member"), money(d.optInt("amount")), ctx.tx("kind_" + d.str("kind"))) + round + (if (d.optBoolean("proof")) " · 📎" else "") + (d.str("by").takeIf { it.isNotEmpty() }?.let { " · " + ctx.tx("by", it) } ?: "")
        "confirm" -> ctx.tx("j_confirm", d.str("member"), money(d.optInt("amount")), ctx.tx("kind_" + d.str("kind"))) + round + " · " + ctx.tx("receipt") + " " + d.str("receipt")
        "reject" -> ctx.tx("j_reject", d.str("member"), money(d.optInt("amount"))) + round + (d.str("reason").takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "")
        "contest" -> ctx.tx("j_contest", d.str("member"), money(d.optInt("amount"))) + round + " · " + d.str("reason")
        "seance", "seance_update" -> ctx.tx("j_seance", d.optInt("round"), d.str("place").ifEmpty { "—" }, d.optInt("present"))
        "expense" -> ctx.tx("j_expense", money(d.optInt("amount")), d.str("reason"))
        "vote_open" -> ctx.tx("j_vote_open", d.str("title"))
        "vote" -> ctx.tx("j_vote", d.str("title"), ctx.tx(d.str("choice")))
        "vote_passed" -> ctx.tx("j_vote_passed", d.str("title"))
        "vote_rejected" -> ctx.tx("j_vote_rejected", d.str("title"))
        "swap" -> ctx.tx("j_swap", d.str("a"), d.optInt("aTurn"), d.str("b"), d.optInt("bTurn"))
        "update" -> ctx.tx("j_update", changes())
        "member_update" -> ctx.tx("j_member_update", d.str("member"), changes())
        "rename" -> ctx.tx("j_rename", d.str("before"), d.str("after"))
        "leave" -> ctx.tx("j_leave", d.str("member"))
        else -> it.str("action")
    }
}

// ---------------------------------------------------------------- onglet Plus
@Composable
private fun MoreTab(x: TView, reload: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var sol by remember { mutableStateOf<String?>(null) }
    var expense by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }
    var reject by remember { mutableStateOf<JSONObject?>(null) }
    val t0 = x.t
    LazyColumn(contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Card {
                Text(t("infos"), fontWeight = FontWeight.Bold)
                KV(listOf(
                    t("amount") to money(t0.optInt("amount")), t("frequency") to ctx.tx("freq_" + t0.str("freq")),
                    t("start") to ctx.dateFull(t0.str("start")), t("order") to ctx.tx(if (t0.str("orderMode") == "draw") "order_draw" else "order_fixed"),
                    t("penalty") to (if (t0.optInt("penalty") > 0) money(t0.optInt("penalty")) + (if (t0.optInt("grace") > 0) " · " + ctx.tx("grace_n", t0.optInt("grace")) else "") else ctx.tx("none")),
                    t("pot") to money(t0.optInt("amount") * maxOf(0, x.members.count { it.str("status") == "active" } - 1)),
                    t("invite_code") to t0.str("code"),
                ))
            }
        }
        item {
            Card {
                Text(t("rules"), fontWeight = FontWeight.Bold)
                Text(t0.str("rules").ifEmpty { t("no_rules") }, fontSize = 14.5.sp)
            }
        }
        if (t0.optInt("solidarity") > 0 || x.solidarity.optInt("in") > 0) item {
            val so = x.solidarity
            Card {
                Text(t("solidarity_fund"), fontWeight = FontWeight.Bold)
                KV(listOf(t("collected") to money(so.optInt("in")), t("spent") to money(so.optInt("out")), t("balance") to money(so.optInt("balance"))))
                if (t0.optInt("solidarity") > 0) Text(t("solidarity_per", money(t0.optInt("solidarity"))), color = C.muted, fontSize = 13.sp)
                if (x.active) BigButton(t("pay_solidarity"), Modifier.fillMaxWidth(), soft = true) { sol = "sol" }
                if (x.treasury) GhostButton(t("add_expense"), Modifier.fillMaxWidth()) { expense = true }
                val pending = x.payments.filter { it.str("kind") != "cot" && it.str("status") in listOf("declared", "contested") }
                if (pending.isNotEmpty() && x.treasury) {
                    Text(t("to_confirm"), fontWeight = FontWeight.Bold)
                    pending.forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${x.name(p.str("member_id"))} · ${money(p.optInt("amount"))} · ${ctx.tx("kind_" + p.str("kind"))}", Modifier.weight(1f), fontSize = 14.sp)
                            if (p.str("member_id") != x.meId) {
                                TextButton(onClick = { act(ctx, scope, reload) { val r = Api.call("/api/pay/confirm", json("id" to x.id, "paymentId" to p.str("id"), "ok" to true)); ctx.toast(ctx.tx("confirmed_receipt", r.str("receipt"))) } }) { Text("✓", color = C.ok) }
                                TextButton(onClick = { reject = p }) { Text("✕", color = C.bad) }
                            }
                        }
                    }
                }
                so.optJSONArray("expenses")?.objects()?.takeIf { it.isNotEmpty() }?.let { ex ->
                    Text(t("expenses"), fontWeight = FontWeight.Bold)
                    ex.forEach { e -> Row { Text("${e.str("reason")} · ${ctx.timeTs(e.optLong("at"))}", Modifier.weight(1f), fontSize = 14.sp); Text("− " + money(e.optInt("amount")), fontWeight = FontWeight.Bold) } }
                }
            }
        }
        if (x.m(x.meId).optInt("penaltyDue") > 0 && x.active) item { BigButton(t("pay_penalty"), Modifier.fillMaxWidth(), soft = true) { sol = "pen" } }
        item {
            Card {
                Text(t("report"), fontWeight = FontWeight.Bold)
                Text(t("report_help"), color = C.muted, fontSize = 13.5.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton(t("share_report"), Modifier.weight(1f), soft = true) { ctx.shareText(reportText(ctx, x)) }
                    BigButton(t("pdf"), Modifier.weight(1f), soft = true) { Report.sharePdf(ctx, x) }
                }
            }
        }
        if (x.president) item { PresidentSettings(x, reload) }
        if (t0.str("status") == "open" && x.role != "president") item { GhostButton(t("leave"), Modifier.fillMaxWidth(), danger = true) { leave = true } }
    }
    sol?.let { kind -> SolSheet(x, kind, reload) { sol = null } }
    if (expense) ExpenseSheet(x, reload) { expense = false }
    if (leave) ConfirmDialog(t("leave"), t("leave_sub"), t("leave"), { leave = false }) { act(ctx, scope, onBack) { Api.call("/api/tontine/leave", json("id" to x.id)) } }
    reject?.let { p -> AskText(t("reject"), t("reject_reason"), t("reject"), { reject = null }) { why -> act(ctx, scope, reload, ctx.tx("rejected")) { Api.call("/api/pay/confirm", json("id" to x.id, "paymentId" to p.str("id"), "ok" to false, "reason" to why)) } } }
}

@Composable
private fun SolSheet(x: TView, kind: String, reload: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var amount by remember { mutableStateOf((if (kind == "sol") x.t.optInt("solidarity") else x.m(x.meId).optInt("penaltyDue")).takeIf { it > 0 }?.toString() ?: "") }
    var proof by remember { mutableStateOf<String?>(null) }
    Sheet(t(if (kind == "sol") "pay_solidarity" else "pay_penalty"), onDismiss) {
        Field(t("amount"), amount, { amount = it.filter(Char::isDigit) }, number = true)
        ProofPicker(proof) { proof = it }
        BigButton(t("declare_btn"), Modifier.fillMaxWidth(), enabled = (amount.toIntOrNull() ?: 0) > 0) {
            act(ctx, scope, { onDismiss(); reload() }, ctx.tx("declared_toast")) { Api.call("/api/pay/declare", json("id" to x.id, "kind" to kind, "amount" to amount.toInt(), "proof" to proof)) }
        }
    }
}

@Composable
private fun ExpenseSheet(x: TView, reload: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var amount by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    Sheet(t("add_expense"), onDismiss) {
        Field(t("amount"), amount, { amount = it.filter(Char::isDigit) }, number = true)
        Field(t("reason"), reason, { reason = it }, placeholder = t("expense_ph"))
        BigButton(t("save"), Modifier.fillMaxWidth(), enabled = (amount.toIntOrNull() ?: 0) > 0 && reason.trim().length >= 3) {
            act(ctx, scope, { onDismiss(); reload() }, ctx.tx("saved")) { Api.call("/api/expense/add", json("id" to x.id, "amount" to amount.toInt(), "reason" to reason.trim())) }
        }
    }
}

@Composable
private fun PresidentSettings(x: TView, reload: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var wa by remember { mutableStateOf(x.t.str("whatsapp")) }
    var rules by remember { mutableStateOf(x.t.str("rules")) }
    var penalty by remember { mutableStateOf(x.t.optInt("penalty").toString()) }
    var grace by remember { mutableStateOf(x.t.optInt("grace").toString()) }
    var sol by remember { mutableStateOf(x.t.optInt("solidarity").toString()) }
    Card(onClick = if (open) null else ({ open = true })) {
        Text(t("president_settings") + if (open) "" else "  ›", fontWeight = FontWeight.Bold)
        if (open) {
            Text(t("settings_logged"), color = C.muted, fontSize = 13.sp)
            Field(t("whatsapp"), wa, { wa = it.trim() })
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(t("penalty"), penalty, { penalty = it.filter(Char::isDigit) }, Modifier.weight(1f), number = true)
                Field(t("grace"), grace, { grace = it.filter(Char::isDigit).take(2) }, Modifier.weight(1f), number = true)
            }
            Field(t("solidarity"), sol, { sol = it.filter(Char::isDigit) }, number = true)
            Field(t("rules"), rules, { rules = it }, lines = 5)
            BigButton(t("save"), Modifier.fillMaxWidth(), soft = true) {
                act(ctx, scope, reload, ctx.tx("saved")) {
                    Api.call("/api/tontine/update", json("id" to x.id, "fields" to json("whatsapp" to wa, "rules" to rules, "penalty" to (penalty.toIntOrNull() ?: 0), "grace" to (grace.toIntOrNull() ?: 0), "solidarity" to (sol.toIntOrNull() ?: 0))))
                }
            }
        }
    }
}

fun reportText(ctx: Context, x: TView): String {
    val lines = mutableListOf(ctx.tx("rep_title", x.t.str("name")), ctx.tx("rep_date", ctx.dateTs(System.currentTimeMillis())), "")
    x.rounds.forEach { r -> lines += "${ctx.tx("round_n", r.optInt("k") + 1)} · ${ctx.dateShort(r.str("date"))} · ${x.name(r.str("beneficiary"))} · ${money(r.optInt("received"))} / ${money(r.optInt("expected"))}" }
    lines += ""; lines += ctx.tx("rep_members")
    x.members.filter { it.str("status") != "left" }.forEach { m ->
        lines += "- ${m.str("name")}" + (m.intOrNull("score")?.let { " · $it %" } ?: "") + (if (m.optInt("late") > 0) " · ${ctx.tx("late_n")} ${m.optInt("late")}" else "") +
            (if (m.optInt("penaltyDue") > 0) " · " + ctx.tx("penalty_due", money(m.optInt("penaltyDue"))) else "")
    }
    if (x.t.optInt("solidarity") > 0 || x.solidarity.optInt("in") > 0) { lines += ""; lines += ctx.tx("rep_solidarity", money(x.solidarity.optInt("balance"))) }
    lines += ""; lines += ctx.tx("min_footer")
    return lines.joinToString("\n")
}

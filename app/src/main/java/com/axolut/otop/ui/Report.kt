package com.axolut.otop.ui

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import com.axolut.otop.data.str
import java.io.File

/** Bilan de la tontine en PDF (A4), à partager dans le groupe WhatsApp. */
object Report {
    fun sharePdf(ctx: Context, x: TView) {
        runCatching {
            val doc = PdfDocument()
            val W = 595; val H = 842; val M = 40f
            var page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, 1).create())
            var c = page.canvas
            var y = M
            var n = 1
            val title = Paint().apply { textSize = 20f; typeface = Typeface.DEFAULT_BOLD; color = 0xFF126B5D.toInt(); isAntiAlias = true }
            val bold = Paint().apply { textSize = 11f; typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true }
            val txt = Paint().apply { textSize = 11f; isAntiAlias = true }
            val line = Paint().apply { color = 0xFFDCE5E2.toInt(); strokeWidth = 1f }
            fun newPageIfNeeded(h: Float) {
                if (y + h > H - M) { doc.finishPage(page); n++; page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, n).create()); c = page.canvas; y = M }
            }
            fun row(cols: List<String>, xs: List<Float>, p: Paint) {
                newPageIfNeeded(18f)
                cols.forEachIndexed { i, s -> c.drawText(s.take(38), xs[i], y, p) }
                y += 6f; c.drawLine(M, y, W - M, y, line); y += 12f
            }
            c.drawText(x.t.str("name"), M, y + 10f, title); y += 34f
            c.drawText(ctx.tx("rep_date", ctx.dateTs(System.currentTimeMillis())) + " · " + money(x.t.optInt("amount")) + " · " + ctx.tx("freq_" + x.t.str("freq")), M, y, txt); y += 24f
            val xs = listOf(M, M + 30f, M + 140f, M + 330f, M + 430f)
            row(listOf("#", ctx.tx("date"), ctx.tx("beneficiary"), ctx.tx("received"), ctx.tx("expected")), xs, bold)
            x.rounds.forEach { r -> row(listOf("${r.optInt("k") + 1}", ctx.dateShort(r.str("date")), x.name(r.str("beneficiary")), money(r.optInt("received")), money(r.optInt("expected"))), xs, txt) }
            y += 14f; newPageIfNeeded(40f)
            c.drawText(ctx.tx("rep_members"), M, y, bold.apply { textSize = 13f }); bold.textSize = 11f; y += 20f
            val xm = listOf(M, M + 170f, M + 290f, M + 370f, M + 430f)
            row(listOf(ctx.tx("member"), ctx.tx("role"), ctx.tx("score"), ctx.tx("late_n"), ctx.tx("penalty_due_k")), xm, bold)
            x.members.filter { it.str("status") != "left" }.forEach { m ->
                row(listOf(m.str("name"), ctx.tx("role_" + m.str("role")), if (m.isNull("score")) "–" else "${m.optInt("score")} %", "${m.optInt("late")}", money(m.optInt("penaltyDue"))), xm, txt)
            }
            if (x.t.optInt("solidarity") > 0 || x.solidarity.optInt("in") > 0) { y += 10f; newPageIfNeeded(20f); c.drawText(ctx.tx("rep_solidarity", money(x.solidarity.optInt("balance"))), M, y, txt); y += 18f }
            y += 10f; newPageIfNeeded(20f)
            c.drawText(ctx.tx("min_footer"), M, y, txt.apply { color = 0xFF5B6D68.toInt() })
            doc.finishPage(page)
            val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
            val f = File(dir, "Bilan-" + x.t.str("name").replace(Regex("[^\\p{L}\\p{N}]+"), "-").take(40) + ".pdf")
            f.outputStream().use { doc.writeTo(it) }
            doc.close()
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        }.onFailure { ctx.toast(ctx.tx("e_generic")) }
    }
}

package com.example.sparklog.sync

import android.content.Context
import com.example.sparklog.data.Prefs
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** A job the server suggests for an invoice order. kind: "exact", "embedded" (number inside text) or "name" (customer name). */
data class InvSuggestion(val jobId: String, val jobNo: Int, val title: String, val customer: String, val kind: String)
data class InvAlloc(val jobId: String, val jobNo: Int, val netOre: Long, val qty: String, val method: String)
data class InvRef(val field: String, val value: String)
data class InvLine(
    val key: String, val article: String, val eNumber: String, val description: String, val qty: String, val unit: String,
    val unitPrice: String, val netOre: Long, val kind: String, val method: String, val alloc: List<InvAlloc>, val unallocatedOre: Long,
)
data class InvOrder(
    val idx: Int, val orderNo: String, val refs: List<InvRef>, val suggestions: List<InvSuggestion>, val notes: List<String>,
    val state: String, val lines: List<InvLine>,
)
data class InvInvoice(
    val extId: Int, val supplier: String, val number: String, val date: String, val type: String, val parseStatus: String,
    val warnings: List<String>, val netOre: Long?, val linesNetOre: Long, val state: String, val orders: List<InvOrder>,
    val isNew: Boolean = false,
)
data class InvList(
    val counts: Map<String, Int>, val total: Int, val items: List<InvInvoice>, val archiveDays: Int = 0,
    val newOpen: Int = 0, val newMatched: Int = 0, val latestSeen: Long = 0,
)
data class InvJobLine(
    val extId: Int, val supplier: String, val invoiceNumber: String, val invoiceDate: String, val orderNo: String, val lineKey: String,
    val article: String, val eNumber: String, val description: String, val qty: String, val unit: String, val unitPrice: String,
    val kind: String, val netOre: Long, val method: String,
)
/** Per job, for the job list: allocated invoice lines, their total, and "extId:lineKey" for each. */
data class InvJobSummary(val lines: Int, val totalOre: Long, val keys: List<String>)
data class InvJobCosts(val totalOre: Long, val lines: List<InvJobLine>)

/** Talks to the SparkLog server's invoice endpoints. The server in turn only reads the accounting system. */
object InvoiceClient {
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private val json = "application/json".toMediaType()

    private fun s(o: JSONObject, k: String) = if (o.isNull(k)) "" else o.optString(k)
    private fun l(o: JSONObject, k: String) = if (o.isNull(k)) 0L else o.optLong(k)

    private fun request(prefs: Prefs, path: String): Request.Builder {
        val url = (prefs.serverUrl.trimEnd('/') + path).toHttpUrlOrNull() ?: error("The server URL is not valid")
        return Request.Builder().url(url).header("Authorization", "Bearer " + prefs.token)
    }

    private fun check(code: Int, body: String) {
        if (code in 200..299) return
        if (code == 401) error("The server rejected the token")
        if (code == 404) {
            val msg = runCatching { JSONObject(body).optString("error") }.getOrDefault("")
            error(if (msg.contains("not set up")) "The invoice link is not set up on the server" else "The server is too old for invoices. Update the server first.")
        }
        val msg = runCatching { JSONObject(body).optString("error") }.getOrDefault("")
        error(if (msg.isNotBlank()) msg else "Server returned $code")
    }

    private fun exec(req: Request): String = http.newCall(req).execute().use { resp ->
        val text = resp.body?.string().orEmpty()
        check(resp.code, text)
        text
    }

    private fun suggestions(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }.map {
        InvSuggestion(s(it, "jobId"), it.optInt("jobNo"), s(it, "title"), s(it, "customer"), s(it, "kind"))
    }

    private fun invoice(v: JSONObject): InvInvoice {
        val orders = v.getJSONArray("orders")
        return InvInvoice(
            extId = v.getInt("extId"), supplier = s(v, "supplier"), number = s(v, "invoiceNumber"), date = s(v, "invoiceDate"),
            type = s(v, "type"), parseStatus = s(v, "parseStatus"),
            warnings = v.optJSONArray("warnings")?.let { w -> (0 until w.length()).map { w.getString(it) } }.orEmpty(),
            netOre = if (v.isNull("netOre")) null else v.optLong("netOre"), linesNetOre = l(v, "linesNetOre"), state = s(v, "state"), isNew = v.optBoolean("isNew"),
            orders = (0 until orders.length()).map { oi ->
                val o = orders.getJSONObject(oi)
                val lines = o.getJSONArray("lines")
                val refs = o.getJSONArray("refs")
                val notes = o.optJSONArray("notes")
                InvOrder(
                    idx = o.getInt("idx"), orderNo = s(o, "orderNo"),
                    refs = (0 until refs.length()).map { InvRef(s(refs.getJSONObject(it), "field"), s(refs.getJSONObject(it), "value")) },
                    suggestions = suggestions(o.getJSONArray("suggestions")),
                    notes = notes?.let { n -> (0 until n.length()).map { n.getString(it) } }.orEmpty(),
                    state = s(o, "state"),
                    lines = (0 until lines.length()).map { li ->
                        val x = lines.getJSONObject(li)
                        val alloc = x.getJSONArray("alloc")
                        InvLine(
                            key = s(x, "key"), article = s(x, "article"), eNumber = s(x, "eNumber"), description = s(x, "description"),
                            qty = s(x, "qty"), unit = s(x, "unit"), unitPrice = s(x, "unitPrice"), netOre = l(x, "netOre"),
                            kind = s(x, "kind"), method = s(x, "method"),
                            alloc = (0 until alloc.length()).map { ai ->
                                val a = alloc.getJSONObject(ai)
                                InvAlloc(s(a, "jobId"), a.optInt("jobNo"), l(a, "netOre"), s(a, "qty"), s(a, "method"))
                            },
                            unallocatedOre = l(x, "unallocatedOre"),
                        )
                    },
                )
            },
        )
    }

    /** state: open, matched, failed or all. Blocking. */
    fun list(prefs: Prefs, state: String, limit: Int = 100, extId: Int? = null, query: String = "", since: Long = 0): InvList {
        val path = "/invoices/list?state=$state&limit=$limit&since=$since" + (extId?.let { "&id=$it" } ?: "") +
            (if (query.isNotBlank()) "&q=" + java.net.URLEncoder.encode(query.trim(), "UTF-8") else "")
        val o = JSONObject(exec(request(prefs, path).get().build()))
        val c = o.getJSONObject("counts")
        val items = o.getJSONArray("items")
        return InvList(c.keys().asSequence().associateWith { c.optInt(it) }, o.optInt("total"), (0 until items.length()).map { invoice(items.getJSONObject(it)) }, o.optInt("archiveDays"),
            o.optJSONObject("new")?.optInt("open") ?: 0, o.optJSONObject("new")?.optInt("matched") ?: 0, o.optLong("latestSeen"))
    }

    fun jobsSummary(prefs: Prefs): Map<String, InvJobSummary> {
        val o = JSONObject(exec(request(prefs, "/invoices/jobs").get().build())).getJSONObject("jobs")
        return o.keys().asSequence().associateWith { id ->
            val e = o.getJSONObject(id)
            val k = e.getJSONArray("keys")
            InvJobSummary(e.optInt("lines"), e.optLong("totalOre"), (0 until k.length()).map { k.getString(it) })
        }
    }

    fun jobCosts(prefs: Prefs, jobId: String): InvJobCosts {
        val o = JSONObject(exec(request(prefs, "/invoices/job?jobId=" + java.net.URLEncoder.encode(jobId, "UTF-8")).get().build()))
        val a = o.getJSONArray("lines")
        return InvJobCosts(l(o, "totalOre"), (0 until a.length()).map { a.getJSONObject(it) }.map {
            InvJobLine(
                it.getInt("extId"), s(it, "supplier"), s(it, "invoiceNumber"), s(it, "invoiceDate"), s(it, "orderNo"), s(it, "lineKey"),
                s(it, "article"), s(it, "eNumber"), s(it, "description"), s(it, "qty"), s(it, "unit"), s(it, "unitPrice"),
                s(it, "kind"), l(it, "netOre"), s(it, "method"),
            )
        })
    }

    private fun post(prefs: Prefs, path: String, body: JSONObject) {
        exec(request(prefs, path).post(body.toString().toRequestBody(json)).build())
    }

    /** Whole order to one job. */
    fun assignOrder(prefs: Prefs, extId: Int, orderIdx: Int, jobId: String) =
        post(prefs, "/invoices/assign", JSONObject().put("extId", extId).put("orderIdx", orderIdx).put("jobId", jobId))

    /** One line, or parts of it: (jobId, netOre or null for the whole line). jobId "" means "belongs to no job". */
    fun assignLine(prefs: Prefs, extId: Int, lineKey: String, parts: List<Pair<String, Long?>>) {
        val entries = JSONArray()
        parts.forEach { (job, net) ->
            entries.put(JSONObject().put("lineKey", lineKey).put("jobId", job).also { if (net != null) it.put("netOre", net) })
        }
        post(prefs, "/invoices/assign", JSONObject().put("extId", extId).put("entries", entries))
    }

    /** Forget the manual choice for a line (it goes back to the automatic match, or to open). */
    fun clearLine(prefs: Prefs, extId: Int, lineKey: String) =
        post(prefs, "/invoices/assign", JSONObject().put("extId", extId).put("clear", JSONArray().put(lineKey)))

    /** Forget the manual choices for several lines at once (an ignored order goes back to Open). */
    fun clearLines(prefs: Prefs, extId: Int, lineKeys: List<String>) =
        post(prefs, "/invoices/assign", JSONObject().put("extId", extId).put("clear", JSONArray(lineKeys)))

    /** Open invoices older than [days] are archived automatically (0 = never). Applies at once. Returns how many were archived. */
    fun setArchiveDays(prefs: Prefs, days: Int): Int {
        val body = JSONObject().put("archiveDays", days).toString().toRequestBody(json)
        return JSONObject(exec(request(prefs, "/invoices/assign").post(body).build())).optInt("invoices")
    }

    /** Ask the server to fetch new invoices from the accounting system now. */
    fun syncNow(prefs: Prefs) = post(prefs, "/invoices/sync", JSONObject())

    /** Downloads the invoice PDF (the server checks its checksum) into the cache and returns the file. Blocking. */
    fun pdf(context: Context, prefs: Prefs, extId: Int): File {
        http.newCall(request(prefs, "/invoices/pdf?id=$extId").get().build()).execute().use { resp ->
            if (!resp.isSuccessful) check(resp.code, resp.body?.string().orEmpty())
            val dir = File(context.cacheDir, "exports").apply { mkdirs() }
            val file = File(dir, "invoice-$extId.pdf")
            file.outputStream().use { out -> resp.body!!.byteStream().copyTo(out) }
            return file
        }
    }
}

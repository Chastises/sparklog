package com.example.sparklog.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.text.KeyboardOptions
import androidx.core.content.FileProvider
import com.example.sparklog.data.Job
import com.example.sparklog.data.Material
import com.example.sparklog.data.jobNo
import com.example.sparklog.sync.InvInvoice
import com.example.sparklog.sync.InvJobCosts
import com.example.sparklog.sync.InvJobLine
import com.example.sparklog.sync.InvLine
import com.example.sparklog.sync.InvList
import com.example.sparklog.sync.InvOrder
import com.example.sparklog.sync.InvoiceClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

// ---------------------------------------------------------------- helpers

private fun kr(ore: Long) = "%.2f".format(ore / 100.0)

private fun stateLabel(state: String) = when (state) {
    "matched" -> "Matched"
    "partial" -> "Partly allocated"
    "suggested" -> "Suggestion waiting"
    "ignored" -> "Ignored (not for any job)"
    else -> "Needs a job"
}

@Composable
private fun stateColor(state: String): Color = when (state) {
    "matched" -> MaterialTheme.colorScheme.primary
    "unmatched" -> MaterialTheme.colorScheme.error
    "ignored" -> MaterialTheme.colorScheme.onSurfaceVariant
    else -> MaterialTheme.colorScheme.tertiary
}

private fun suggestionHow(kind: String) = when (kind) {
    "exact" -> "job number in the reference"
    "embedded" -> "job number inside the reference text"
    else -> "customer name in the reference"
}

private fun invoiceTitle(i: InvInvoice) = listOf(i.supplier, i.number).filter { it.isNotBlank() }.joinToString("  ")

// ---------------------------------------------------------------- the list

/** Supplier invoices read from the accounting system, with the job each order belongs to. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvoicesScreen(vm: MainVm) {
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf("open") }
    var limit by remember { mutableIntStateOf(100) }
    var reload by remember { mutableIntStateOf(0) }
    var data by remember { mutableStateOf<InvList?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<Int?>(null) }
    var cleanup by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(filter, limit, reload) {
        if (vm.prefs.serverUrl.isBlank() || vm.prefs.token.isBlank()) {
            error = "Set up the server in Admin first."
            return@LaunchedEffect
        }
        loading = true
        try {
            data = withContext(Dispatchers.IO) { InvoiceClient.list(vm.prefs, filter, limit) }
            error = null
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        val counts = data?.counts.orEmpty()
        val needs = (counts["unmatched"] ?: 0) + (counts["suggested"] ?: 0) + (counts["partial"] ?: 0)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (data == null) "Supplier invoices" else "$needs need a job · ${counts["matched"] ?: 0} matched",
                style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
            )
            TextButton(enabled = !loading, onClick = {
                scope.launch {
                    try { withContext(Dispatchers.IO) { InvoiceClient.syncNow(vm.prefs) } } catch (e: Exception) { error = e.message }
                    kotlinx.coroutines.delay(1500)
                    reload++
                }
            }) { Text("Fetch new") }
        }
        val filters = listOf("open" to "Open", "matched" to "Matched", "ignored" to "Ignored", "failed" to "Problems")
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            filters.forEachIndexed { i, (id, label) ->
                SegmentedButton(
                    selected = filter == id, onClick = { filter = id },
                    shape = SegmentedButtonDefaults.itemShape(i, filters.size), icon = {},
                ) { Text(if (id == "failed" && (counts["failed"] ?: 0) > 0) "$label (${counts["failed"]})" else label) }
            }
        }
        if (loading && data == null) Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
        notice?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.primary) }
        if (filter == "open" && (data?.items?.isNotEmpty() == true)) {
            TextButton(onClick = { cleanup = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Clean up old ones\u2026") }
        }
        val items = data?.items.orEmpty()
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            if (data != null && items.isEmpty() && error == null) {
                item {
                    Text(
                        when (filter) {
                            "open" -> "Nothing waits for a job."
                            "matched" -> "No matched invoices yet."
                            "ignored" -> "Nothing has been ignored."
                            else -> "All invoices were read without problems."
                        },
                        Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(items, key = { it.extId }) { inv -> InvoiceCard(inv) { open = inv.extId } }
            val total = data?.total ?: 0
            if (total > items.size) {
                item { TextButton(onClick = { limit += 100 }, modifier = Modifier.padding(8.dp)) { Text("Show more (${total - items.size} left)") } }
            }
        }
    }

    if (cleanup) {
        val today = LocalDate.now()
        val options = listOf(
            "Older than 1 month" to today.minusDays(30).toString(),
            "Older than 3 months" to today.minusDays(90).toString(),
            "All open ones" to today.plusDays(1).toString(),
        )
        AlertDialog(
            onDismissRequest = { cleanup = false },
            title = { Text("Clean up open invoices") },
            text = {
                Column {
                    Text("Marks open invoices as \"not for any job\", for orders that are already invoiced or will never match. " +
                        "Invoices with a job are never touched, and you can bring any back from the Ignored list.")
                    options.forEach { (label, date) ->
                        TextButton(onClick = {
                            cleanup = false
                            scope.launch {
                                try {
                                    val n = withContext(Dispatchers.IO) { InvoiceClient.ignoreBefore(vm.prefs, date) }
                                    notice = if (n == 1) "1 invoice ignored" else "$n invoices ignored"
                                    reload++
                                } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
                            }
                        }) { Text(label) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { cleanup = false }) { Text("Cancel") } },
        )
    }

    open?.let { id ->
        Dialog(onDismissRequest = { open = null; reload++ }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize()) { InvoiceDetailScreen(vm, id, onBack = { open = null; reload++ }) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InvoiceCard(inv: InvInvoice, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(invoiceTitle(inv), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(kr(inv.linesNetOre) + " kr", style = MaterialTheme.typography.titleSmall)
            }
            Text(
                listOf(inv.date, if (inv.type == "credit") "credit note" else "").filter { it.isNotBlank() }.joinToString(" · "),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
            val refs = inv.orders.flatMap { o -> o.refs.map { it.value } }.distinct().joinToString(", ")
            if (refs.isNotBlank()) Text("Reference: $refs", style = MaterialTheme.typography.bodyMedium)
            Text(stateLabel(inv.state), color = stateColor(inv.state), style = MaterialTheme.typography.labelLarge)
            if (inv.parseStatus != "ok") {
                Text("Check this one: the lines do not add up to the invoice", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

// ---------------------------------------------------------------- one invoice

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvoiceDetailScreen(vm: MainVm, extId: Int, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var inv by remember { mutableStateOf<InvInvoice?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<InvOrder?>(null) }
    var lineDialog by remember { mutableStateOf<Pair<InvOrder, InvLine>?>(null) }
    var pdfBusy by remember { mutableStateOf(false) }

    LaunchedEffect(extId, reload) {
        try {
            inv = withContext(Dispatchers.IO) { InvoiceClient.list(vm.prefs, "all", 1, extId).items.firstOrNull() }
            error = if (inv == null) "This invoice is no longer available." else null
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        }
    }

    fun change(block: () -> Unit) {
        scope.launch {
            try { withContext(Dispatchers.IO) { block() }; reload++ } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(inv?.let { invoiceTitle(it) } ?: "Supplier invoice", maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    TextButton(enabled = !pdfBusy, onClick = {
                        pdfBusy = true
                        scope.launch {
                            try {
                                val file = withContext(Dispatchers.IO) { InvoiceClient.pdf(context, vm.prefs, extId) }
                                val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                                val view = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, "application/pdf")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(Intent.createChooser(view, "Open invoice").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (e: Exception) {
                                error = e.message ?: "Could not open the PDF"
                            }
                            pdfBusy = false
                        }
                    }) { Text(if (pdfBusy) "Loading\u2026" else "Open PDF") }
                },
            )
        },
    ) { padding ->
        val i = inv
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 48.dp)) {
            error?.let { item { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) } }
            if (i == null) return@LazyColumn
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text(listOf(i.date, if (i.type == "credit") "Credit note" else "Invoice").filter { it.isNotBlank() }.joinToString(" · "))
                        Text("Lines ${kr(i.linesNetOre)} kr ex VAT", style = MaterialTheme.typography.titleMedium)
                        if (i.netOre != null) Text("Invoice total ${kr(i.netOre)} kr ex VAT", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (i.parseStatus != "ok") {
                            Text(
                                "The lines read from this invoice do not match its total. Open the PDF and check before you rely on the costs.",
                                color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp),
                            )
                            i.warnings.take(3).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
            i.orders.forEach { o ->
                item(key = "o${o.idx}") {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (o.orderNo.isBlank()) "Order" else "Order ${o.orderNo}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                Text(stateLabel(o.state), color = stateColor(o.state), style = MaterialTheme.typography.labelLarge)
                            }
                            if (o.refs.isEmpty()) Text("No reference on this order.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            o.refs.forEach { Text("${it.field}: ${it.value}", style = MaterialTheme.typography.bodyMedium) }
                            o.notes.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            if (o.state != "matched") {
                                o.suggestions.forEach { s ->
                                    OutlinedButton(
                                        onClick = { change { InvoiceClient.assignOrder(vm.prefs, extId, o.idx, s.jobId) } },
                                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                    ) {
                                        Column(Modifier.fillMaxWidth()) {
                                            Text("Use job ${jobNo(s.jobNo)} ${listOf(s.customer, s.title).filter { it.isNotBlank() }.joinToString(" - ")}", maxLines = 2)
                                            Text("Suggested: ${suggestionHow(s.kind)}", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                            Row(Modifier.padding(top = 4.dp)) {
                                TextButton(onClick = { picking = o }) { Text("Choose job") }
                                if (o.state == "ignored") {
                                    TextButton(onClick = {
                                        change { InvoiceClient.clearLines(vm.prefs, extId, o.lines.filter { it.method == "manual" }.map { it.key }) }
                                    }) { Text("Put back in Open") }
                                } else if (o.state != "matched") {
                                    TextButton(onClick = { change { InvoiceClient.assignOrder(vm.prefs, extId, o.idx, "") } }) { Text("Not for any job") }
                                }
                            }
                        }
                    }
                }
                items(o.lines, key = { "l${o.idx}-${it.key}" }) { line ->
                    Column(Modifier.fillMaxWidth().clickable { lineDialog = o to line }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row {
                            Text(
                                line.description.ifBlank { line.article },
                                modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (line.kind == "charge") FontWeight.Normal else FontWeight.Medium,
                            )
                            Text(kr(line.netOre) + " kr", modifier = Modifier.padding(start = 8.dp))
                        }
                        val sub = listOf(
                            if (line.kind == "charge") "Freight or fee" else "",
                            listOf(line.qty, line.unit).filter { it.isNotBlank() }.joinToString(" "),
                            line.eNumber.takeIf { it.isNotBlank() }?.let { "E$it" } ?: line.article,
                        ).filter { it.isNotBlank() }.joinToString(" · ")
                        if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val where = when {
                            line.alloc.isEmpty() -> "Not allocated"
                            else -> line.alloc.joinToString(", ") {
                                (if (it.jobId.isBlank()) "No job" else "Job ${jobNo(it.jobNo)}") +
                                    (if (line.alloc.size > 1 || it.netOre != line.netOre) " ${kr(it.netOre)}" else "")
                            } + (if (line.unallocatedOre != 0L) " · ${kr(line.unallocatedOre)} left" else "") +
                                (if (line.method == "auto") " (automatic)" else "")
                        }
                        Text(where, style = MaterialTheme.typography.labelMedium,
                            color = if (line.alloc.isEmpty() || line.unallocatedOre != 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                        HorizontalDivider(Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
    }

    picking?.let { o ->
        JobChooserDialog(vm, "Job for this order", allowNone = false, onDismiss = { picking = null }) { jobId ->
            picking = null
            change { InvoiceClient.assignOrder(vm.prefs, extId, o.idx, jobId) }
        }
    }
    lineDialog?.let { (_, line) ->
        LineDialog(
            vm, line, onDismiss = { lineDialog = null },
            onAssign = { jobId -> lineDialog = null; change { InvoiceClient.assignLine(vm.prefs, extId, line.key, listOf(jobId to null)) } },
            onSplit = { parts -> lineDialog = null; change { InvoiceClient.assignLine(vm.prefs, extId, line.key, parts) } },
            onReset = { lineDialog = null; change { InvoiceClient.clearLine(vm.prefs, extId, line.key) } },
        )
    }
}

// ---------------------------------------------------------------- dialogs

/** A list of jobs to choose from. Jobs that do not have a server number yet cannot be used, the server does not know them. */
@Composable
private fun JobChooserDialog(vm: MainVm, title: String, allowNone: Boolean, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val jobs by vm.jobs.collectAsState()
    val customers by vm.customers.collectAsState()
    val names = customers.associate { it.id to it.name }
    val usable = jobs.filter { it.number > 0 }.sortedWith(compareBy<Job>({ it.finished }, { -it.number }))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                if (allowNone) item {
                    Text("Not for any job", Modifier.fillMaxWidth().clickable { onPick("") }.padding(vertical = 12.dp), fontWeight = FontWeight.Medium)
                    HorizontalDivider()
                }
                items(usable, key = { it.id }) { j ->
                    Text(
                        jobLabel(j, names) + if (j.finished) " (finished)" else "",
                        Modifier.fillMaxWidth().clickable { onPick(j.id) }.padding(vertical = 12.dp),
                    )
                    HorizontalDivider()
                }
                if (usable.isEmpty()) item { Text("No jobs with a confirmed number yet. Sync first.") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LineDialog(
    vm: MainVm, line: InvLine, onDismiss: () -> Unit, onAssign: (String) -> Unit,
    onSplit: (List<Pair<String, Long?>>) -> Unit, onReset: () -> Unit,
) {
    var mode by remember { mutableStateOf("menu") } // menu, one, split-a, split-b
    var splitJob by remember { mutableStateOf("") }
    var splitKr by remember { mutableStateOf("") }
    var splitErr by remember { mutableStateOf<String?>(null) }
    val sign = if (line.netOre < 0) -1L else 1L
    when (mode) {
        "one" -> JobChooserDialog(vm, "Job for this line", allowNone = false, onDismiss = onDismiss) { onAssign(it) }
        "split-a" -> JobChooserDialog(vm, "First job", allowNone = false, onDismiss = onDismiss) { splitJob = it; mode = "split-amount" }
        "split-b" -> JobChooserDialog(vm, "Job for the rest", allowNone = true, onDismiss = onDismiss) { other ->
            val first = Math.round((splitKr.replace(',', '.').toDoubleOrNull() ?: 0.0) * 100.0) * sign
            val rest = line.netOre - first
            onSplit(buildList<Pair<String, Long?>> {
                add(splitJob to first)
                if (rest != 0L) add(other to rest)
            }.let { parts -> if (parts.size == 2 && parts[0].first == parts[1].first) listOf(parts[0].first to null) else parts })
        }
        "split-amount" -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("How much goes to the first job?") },
            text = {
                Column {
                    Text("The line is ${kr(line.netOre)} kr. Enter the part for the first job; you choose where the rest goes next.")
                    OutlinedTextField(
                        value = splitKr, onValueChange = { splitKr = it; splitErr = null }, label = { Text("Amount (kr)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
                    )
                    splitErr?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = splitKr.replace(',', '.').toDoubleOrNull()
                    val ore = if (v == null) 0L else Math.round(Math.abs(v) * 100.0)
                    if (ore <= 0L || ore >= Math.abs(line.netOre)) splitErr = "Enter an amount between 0 and ${kr(Math.abs(line.netOre))}"
                    else { splitKr = (ore / 100.0).toString(); mode = "split-b" }
                }) { Text("Next") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
        else -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(line.description.ifBlank { line.article }, maxLines = 2) },
            text = {
                Column {
                    Text("${kr(line.netOre)} kr" + if (line.qty.isNotBlank()) " · ${line.qty} ${line.unit}" else "")
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { mode = "one" }) { Text("Choose a job for this line") }
                    TextButton(onClick = { mode = "split-a" }) { Text("Split between two jobs") }
                    TextButton(onClick = { onAssign("") }) { Text("Not for any job") }
                    if (line.method == "manual") TextButton(onClick = onReset) { Text("Undo my choice") }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        )
    }
}

// ---------------------------------------------------------------- on a job

/** On the job screen: what supplier invoices have been allocated to this job, with a way to turn the lines into materials. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JobInvoiceCard(vm: MainVm, job: Job) {
    var costs by remember { mutableStateOf<InvJobCosts?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var show by remember { mutableStateOf(false) }
    val materials by vm.allMaterials.collectAsState()
    LaunchedEffect(job.id, reload) {
        if (vm.prefs.serverUrl.isBlank() || vm.prefs.token.isBlank() || job.number <= 0) return@LaunchedEffect
        costs = try { withContext(Dispatchers.IO) { InvoiceClient.jobCosts(vm.prefs, job.id) } } catch (e: Exception) { costs }
    }
    val c = costs ?: return
    if (c.lines.isEmpty()) return
    val added = materials.filter { !it.deleted && it.source.startsWith("inv:") }.map { it.source }.toSet()
    val open = c.lines.count { materialSource(it, job.id) !in added }
    Card(onClick = { show = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("Supplier invoices", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${kr(c.totalOre)} kr ex VAT · ${c.lines.size} lines", style = MaterialTheme.typography.titleMedium)
            Text(
                if (open > 0) "$open not added to materials yet" else "All added to materials",
                color = if (open > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
    if (show) {
        Dialog(onDismissRequest = { show = false; reload++ }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                JobInvoiceLines(vm, job, c, added, onBack = { show = false; reload++ })
            }
        }
    }
}

private fun materialSource(l: InvJobLine, jobId: String) = "inv:${l.extId}:${l.lineKey}:$jobId"

private fun toMaterial(l: InvJobLine, job: Job): Material {
    val qty = l.qty.toDoubleOrNull()?.takeIf { it != 0.0 } ?: 1.0
    val unit = when (l.unit.uppercase()) { "", "ST", "STYCK" -> "pcs"; "M" -> "m"; else -> l.unit.lowercase() }
    return Material(
        date = l.invoiceDate.ifBlank { LocalDate.now().toString() },
        jobId = job.id, customerId = job.customerId, eNumber = l.eNumber,
        name = l.description.ifBlank { l.article }.take(120),
        quantity = qty, unit = if (l.qty.isBlank()) "pcs" else unit,
        unitPrice = l.netOre / 100.0 / qty, // price per unit after discount, ex VAT
        supplier = l.supplier, invoiceRef = l.invoiceNumber, source = materialSource(l, job.id),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JobInvoiceLines(vm: MainVm, job: Job, costs: InvJobCosts, added: Set<String>, onBack: () -> Unit) {
    val materials by vm.allMaterials.collectAsState()
    val have = materials.filter { !it.deleted && it.source.startsWith("inv:") }.map { it.source }.toSet().ifEmpty { added }
    val todo = costs.lines.filter { materialSource(it, job.id) !in have }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Invoices for job ${jobNo(job.number)}", maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 48.dp)) {
            item {
                Column(Modifier.padding(16.dp)) {
                    Text("${kr(costs.totalOre)} kr ex VAT", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Adding a line to materials uses it for the job's price with your markup. Lines you add here are not changed " +
                            "when the invoice is read again.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (todo.isNotEmpty()) {
                        Button1(onClick = { todo.forEach { vm.save(toMaterial(it, job)) } }, text = "Add all ${todo.size} to materials")
                    }
                }
            }
            items(costs.lines, key = { "${it.extId}-${it.lineKey}" }) { l ->
                val done = materialSource(l, job.id) in have
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row {
                        Text(l.description.ifBlank { l.article }, Modifier.weight(1f))
                        Text(kr(l.netOre) + " kr", Modifier.padding(start = 8.dp))
                    }
                    Text(
                        listOf(l.supplier, l.invoiceNumber, l.invoiceDate, if (l.kind == "charge") "freight or fee" else "").filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (done) Text("Added to materials", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    else TextButton(onClick = { vm.save(toMaterial(l, job)) }) { Text("Add to materials") }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun Button1(onClick: () -> Unit, text: String) {
    androidx.compose.material3.Button(onClick = onClick, modifier = Modifier.padding(top = 8.dp)) { Text(text) }
}

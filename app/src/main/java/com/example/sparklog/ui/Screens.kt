package com.example.sparklog.ui

import android.Manifest
import android.content.Intent
import com.example.sparklog.export.JobExport
import com.example.sparklog.export.JobExportData
import com.example.sparklog.export.Markup
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Work
import androidx.compose.material.icons.filled.Settings
import com.example.sparklog.data.Customer
import com.example.sparklog.data.Job
import com.example.sparklog.data.Note
import com.example.sparklog.data.jobNo
import com.example.sparklog.data.finishDate
import com.example.sparklog.data.Todo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.sparklog.data.Material
import com.example.sparklog.data.Trip
import com.example.sparklog.data.WorkEntry
import com.example.sparklog.reminder.ReminderScheduler
import com.example.sparklog.tracking.TripTrackingService
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

// ---------------------------------------------------------------- root

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SparkLogRoot(initialDay: LocalDate?, initialTab: String?, vm: MainVm = viewModel()) {
    var tab by rememberSaveable { mutableIntStateOf(if (initialTab == "todo") 3 else 0) }
    var jobsSection by rememberSaveable { mutableIntStateOf(0) } // 0 jobs, 1 customers, 2 trips, 3 materials, 4 invoices
    var day by rememberSaveable { mutableStateOf(initialDay?.toString()) }
    var openJob by rememberSaveable { mutableStateOf<String?>(null) }
    var materialsJob by rememberSaveable { mutableStateOf<String?>(null) } // job id or NO_JOB
    var sub by rememberSaveable { mutableStateOf<String?>(null) } // "settings" or "admin"
    val invoicesNew by vm.invoiceNew.collectAsState()
    LaunchedEffect(tab, jobsSection) {
        while (true) { // keeps the invoice badge fresh while the app is open
            vm.refreshInvoiceBadge()
            kotlinx.coroutines.delay(300_000)
        }
    }

    val selected = day
    if (selected != null) {
        BackHandler { day = null }
        DayScreen(vm, LocalDate.parse(selected), onBack = { day = null })
        return
    }
    val materialsToShow = materialsJob
    if (materialsToShow != null) {
        BackHandler { materialsJob = null }
        JobMaterialsScreen(vm, materialsToShow, onBack = { materialsJob = null })
        return
    }
    val jobToShow = openJob
    if (jobToShow != null) {
        BackHandler { openJob = null }
        JobDetailScreen(vm, jobToShow, onBack = { openJob = null }, onOpenMaterials = { materialsJob = it })
        return
    }
    val subScreen = sub
    if (subScreen != null) {
        val inAdmin = subScreen == "admin"
        val back = { sub = if (inAdmin) "settings" else null }
        BackHandler { back() }
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (inAdmin) "Admin" else "Settings") },
                    navigationIcon = { IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                )
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                if (inAdmin) AdminScreen(vm) else SettingsScreen(vm, onOpenAdmin = { sub = "admin" })
            }
        }
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                val items = listOf(
                    "Home" to Icons.Default.Home,
                    "Calendar" to Icons.Default.CalendarMonth,
                    "Jobs" to Icons.Default.Work,
                    "To-do" to Icons.Default.Checklist,
                )
                items.forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = {
                            if (label == "Jobs" && invoicesNew > 0) BadgedBox(badge = { Badge() }) { Icon(icon, contentDescription = label) }
                            else Icon(icon, contentDescription = label)
                        },
                        label = { Text(label) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                0 -> HomeScreen(
                    vm,
                    onOpenDay = { day = it.toString() },
                    onGoTab = { tab = it },
                    onOpenSub = { sub = it },
                    onOpenJobs = { section -> jobsSection = section; tab = 2 },
                    onOpenJob = { openJob = it },
                )
                1 -> CalendarScreen(vm, onOpenDay = { day = it.toString() })
                2 -> JobsHub(vm, jobsSection, onSection = { jobsSection = it }, onOpenJob = { openJob = it }, onOpenMaterials = { materialsJob = it })
                else -> TodoScreen(vm)
            }
        }
    }
}

// ---------------------------------------------------------------- jobs hub

/** Everything that hangs off a job lives here: jobs, customers, driving and materials. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun JobsHub(vm: MainVm, section: Int, onSection: (Int) -> Unit, onOpenJob: (String) -> Unit, onOpenMaterials: (String) -> Unit) {
    val invoicesNew by vm.invoiceNew.collectAsState()
    val titles = listOf("Jobs", "Customers", "Trips", "Materials", "Invoices") // indexed by section id
    val order = listOf(0, 3, 4, 2, 1) // order shown: Jobs, Materials, Invoices, Trips, Customers
    Column(Modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            order.forEachIndexed { pos, id ->
                SegmentedButton(
                    selected = section == id,
                    onClick = { onSection(id) },
                    shape = SegmentedButtonDefaults.itemShape(index = pos, count = order.size),
                    icon = {},
                ) {
                    if (id == 4 && invoicesNew > 0) {
                        BadgedBox(badge = { Badge { Text(if (invoicesNew > 99) "99+" else invoicesNew.toString()) } }) {
                            Text(titles[id], maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall)
                        }
                    } else {
                        Text(titles[id], maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (section) {
                0 -> JobsScreen(vm, onOpenJob)
                1 -> CustomersScreen(vm)
                2 -> DriveScreen(vm)
                4 -> InvoicesScreen(vm)
                else -> MaterialsScreen(vm, onOpenMaterials)
            }
        }
    }
}

// ---------------------------------------------------------------- home

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: MainVm,
    onOpenDay: (LocalDate) -> Unit,
    onGoTab: (Int) -> Unit,
    onOpenSub: (String) -> Unit,
    onOpenJobs: (Int) -> Unit,
    onOpenJob: (String) -> Unit,
) {
    val today = LocalDate.now()
    val ds = today.toString()
    val work by remember(ds) { vm.workDay(ds) }.collectAsState(emptyList())
    val trips by remember(ds) { vm.tripsDay(ds) }.collectAsState(emptyList())
    val materials by remember(ds) { vm.materialsDay(ds) }.collectAsState(emptyList())
    val todos by vm.todos.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val allMaterials by vm.allMaterials.collectAsState()
    val allWork by vm.allWork.collectAsState()
    val allTrips by vm.allTrips.collectAsState()
    val names = rememberNames(vm)

    val notes by vm.notes.collectAsState()
    var editNote by remember { mutableStateOf<Note?>(null) }
    var newNote by remember { mutableStateOf(false) }

    val weekday = today.dayOfWeek != DayOfWeek.SATURDAY && today.dayOfWeek != DayOfWeek.SUNDAY
    val now = System.currentTimeMillis()
    val open = todos.filter { !it.done }
    val overdue = open.filter { it.finishDate()?.isBefore(today) == true }
    val upcoming = open.sortedWith(compareBy({ if (it.finishBy.isBlank()) 1 else 0 }, { it.finishBy }, { it.dueAt })).take(3)
    val needJob = allMaterials.count { it.source == "invoice" && it.jobId.isBlank() }
    var invoiceNews by remember { mutableStateOf<com.example.sparklog.sync.InvList?>(null) }
    LaunchedEffect(Unit) {
        if (vm.prefs.serverUrl.isBlank() || vm.prefs.token.isBlank()) return@LaunchedEffect
        invoiceNews = try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.example.sparklog.sync.InvoiceClient.list(vm.prefs, "open", 1, since = vm.prefs.invoicesSeen)
            }
        } catch (e: Exception) { null } // no server, old server or offline: simply no card
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    today.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text("SparkLog", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { onOpenSub("settings") }) { Icon(Icons.Default.Settings, "Settings") }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Today", style = MaterialTheme.typography.titleMedium)
                Text("${fmt(work.sumOf { it.hours })} h worked")
                Text("${fmt(trips.sumOf { it.km })} km driven, ${materials.size} material lines")
                if (weekday && work.isEmpty()) {
                    Text("Today's work is not logged yet.", color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp))
                }
                Button(onClick = { onOpenDay(today) }, modifier = Modifier.padding(top = 8.dp)) {
                    Text(if (work.isEmpty()) "Log today's work" else "Open today")
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("To-do", style = MaterialTheme.typography.titleMedium)
                if (open.isEmpty()) {
                    Text("Nothing to do.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(
                        "${open.size} open" + if (overdue.isNotEmpty()) ", ${overdue.size} overdue" else "",
                        color = if (overdue.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                    upcoming.forEach { t ->
                        val due = t.finishDate()?.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))
                        Text("• ${t.title}" + (due?.let { " ($it)" } ?: ""), modifier = Modifier.padding(top = 2.dp))
                    }
                }
                OutlinedButton(onClick = { onGoTab(3) }, modifier = Modifier.padding(top = 8.dp)) { Text("Open to-do list") }
            }
        }

        invoiceNews?.let { inv ->
            val waiting = (inv.counts["unmatched"] ?: 0) + (inv.counts["suggested"] ?: 0) + (inv.counts["partial"] ?: 0)
            if (waiting > 0 || inv.newMatched > 0) {
                Card(onClick = { onOpenJobs(4) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Supplier invoices", style = MaterialTheme.typography.titleMedium)
                        if (inv.newMatched > 0) {
                            Text(
                                if (inv.newMatched == 1) "1 new invoice matched to a job" else "${inv.newMatched} new invoices matched to jobs",
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (waiting > 0) {
                            Text(
                                if (waiting == 1) "1 waiting for a job" else "$waiting waiting for a job",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Ongoing jobs", style = MaterialTheme.typography.titleMedium)
                val ongoingJobs = jobs.filter { !it.finished }.sortedByDescending { if (it.number == 0) Int.MAX_VALUE else it.number }
                if (ongoingJobs.isEmpty()) {
                    Text("No ongoing jobs.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text("To invoice so far, ex VAT", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ongoingJobs.take(6).forEach { j ->
                    val markup = if (j.markupPercent >= 0) j.markupPercent else vm.prefs.defaultMarkup.toDouble()
                    val d = JobExportData(
                        j, null, allWork.filter { it.jobId == j.id }, allTrips.filter { it.jobId == j.id },
                        allMaterials.filter { it.jobId == j.id }, markup,
                        if (j.hourlyRate >= 0) j.hourlyRate else vm.prefs.hourlyRate.toDouble(),
                        if (j.ratePer10Km >= 0) j.ratePer10Km else vm.prefs.ratePer10Km.toDouble(),
                        if (j.calloutFee >= 0) j.calloutFee else vm.prefs.calloutFee.toDouble(),
                    )
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpenJob(j.id) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${jobNo(j.number)} ${j.title.ifBlank { names[j.customerId].orEmpty() }}".trim(),
                            Modifier.weight(1f), maxLines = 1)
                        Text("${money(d.totalExVat)} kr", style = MaterialTheme.typography.titleSmall)
                    }
                }
                if (ongoingJobs.size > 6) {
                    TextButton(onClick = { onOpenJobs(0) }) { Text("All ${ongoingJobs.size} ongoing jobs") }
                }
                if (needJob > 0) {
                    Text("$needJob imported invoice lines need a job", color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 4.dp))
                    OutlinedButton(onClick = { onOpenJobs(3) }, modifier = Modifier.padding(top = 8.dp)) {
                        Text("Open materials")
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Notes", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { newNote = true }) { Text("Add note") }
                }
                if (notes.isEmpty()) {
                    Text("Pin anything here: gate codes, supplier numbers, reminders to yourself.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                notes.forEach { n ->
                    Column(Modifier.fillMaxWidth().clickable { editNote = n }.padding(vertical = 8.dp)) {
                        if (n.title.isNotBlank()) Text(n.title, style = MaterialTheme.typography.titleSmall)
                        if (n.text.isNotBlank()) Text(n.text, maxLines = 4)
                    }
                }
            }
        }
    }

    if (newNote || editNote != null) {
        val existing = editNote
        var title by remember(existing) { mutableStateOf(existing?.title.orEmpty()) }
        var text by remember(existing) { mutableStateOf(existing?.text.orEmpty()) }
        val close = { newNote = false; editNote = null }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(if (existing == null) "New note" else "Note") },
            text = {
                Column {
                    OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(text, { text = it }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth().height(160.dp))
                }
            },
            confirmButton = {
                TextButton(
                    enabled = title.isNotBlank() || text.isNotBlank(),
                    onClick = {
                        vm.save((existing ?: Note()).copy(title = title.trim(), text = text))
                        close()
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                Row {
                    if (existing != null) {
                        TextButton(onClick = { vm.delete(existing); close() }) {
                            Text("Delete", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    TextButton(onClick = close) { Text("Cancel") }
                }
            },
        )
    }
}

// ---------------------------------------------------------------- to-do

@Composable
fun TodoScreen(vm: MainVm) {
    val todos by vm.todos.collectAsState()
    val names = rememberNames(vm)
    var showDone by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<Any?>(null) }
    val now = System.currentTimeMillis()
    val today = LocalDate.now()

    val open = todos.filter { !it.done }
        .sortedWith(compareBy({ if (it.finishBy.isBlank()) 1 else 0 }, { it.finishBy }, { it.dueAt }, { it.title.lowercase() }))
    val done = todos.filter { it.done }.sortedByDescending { it.updatedAt }

    fun dateOf(t: Todo) = t.finishDate()
    val overdue = open.filter { t -> dateOf(t)?.isBefore(today) == true }
    val todayList = open.filter { t -> dateOf(t) == today }
    val upcoming = open.filter { t -> dateOf(t)?.isAfter(today) == true }
    val undated = open.filter { dateOf(it) == null }

    val errorColor = MaterialTheme.colorScheme.error
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 4.dp, bottom = 96.dp)) {
            fun section(title: String, list: List<Todo>, color: Color = Color.Unspecified) {
                if (list.isEmpty()) return
                item(key = "h-$title") { TodoHeader(title, list.size, color) }
                items(list, key = { it.id }) { t -> TodoRow(t, names, now, onToggle = { vm.save(t.copy(done = !t.done)) }) { dialog = t } }
            }
            section("Overdue", overdue, errorColor)
            section("Today", todayList)
            section("Upcoming", upcoming)
            section("No date", undated)
            if (done.isNotEmpty()) {
                item {
                    TextButton(onClick = { showDone = !showDone }, modifier = Modifier.padding(start = 8.dp, top = 8.dp)) {
                        Text(if (showDone) "Hide done (${done.size})" else "Show done (${done.size})")
                    }
                }
                if (showDone) items(done, key = { it.id }) { t -> TodoRow(t, names, now, onToggle = { vm.save(t.copy(done = !t.done)) }) { dialog = t } }
            }
        }
        if (todos.isEmpty()) {
            Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Nothing to do", style = MaterialTheme.typography.titleMedium)
                Text("Tap + to add a to-do.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (open.isEmpty()) {
            Text("All done \u2713", Modifier.align(Alignment.TopCenter).padding(top = 24.dp),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        FloatingActionButton(
            onClick = { dialog = "new" },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) { Icon(Icons.Default.Add, "Add to-do") }
    }

    when (val d = dialog) {
        "new" -> TodoDialog(vm, null, { vm.save(it); dialog = null }, null) { dialog = null }
        is Todo -> TodoDialog(vm, d, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        else -> Unit
    }
}

@Composable
private fun TodoHeader(title: String, count: Int, color: Color) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall,
            color = if (color == Color.Unspecified) MaterialTheme.colorScheme.primary else color,
            modifier = Modifier.weight(1f))
        Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TodoRow(t: Todo, names: Map<String, String>, now: Long, showJob: Boolean = true, onToggle: () -> Unit, onClick: () -> Unit) {
    val finish = t.finishDate()
    val finishText = finish?.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))?.let { "Finish by $it" }
    val remind = dueToDateTime(t.dueAt)?.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH))
    val overdue = !t.done && finish?.isBefore(LocalDate.now()) == true
    val job = if (showJob && t.jobId.isNotBlank()) customerLabel(names, t.jobId, "") else ""
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = if (overdue) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (t.done) 0.3f else 0.6f),
        ),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = t.done, onCheckedChange = { onToggle() })
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(
                    t.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (t.done) muted else MaterialTheme.colorScheme.onSurface,
                    textDecoration = if (t.done) TextDecoration.LineThrough else null,
                )
                if (finishText != null) {
                    Text(finishText, style = MaterialTheme.typography.labelLarge,
                        color = if (overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
                if (remind != null) Text("Reminder $remind", style = MaterialTheme.typography.bodySmall, color = muted)
                if (job.isNotBlank()) Text(job, style = MaterialTheme.typography.bodySmall, color = muted)
                if (t.notes.isNotBlank()) Text(t.notes, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 2)
            }
        }
    }
}

// ---------------------------------------------------------------- calendar

private val WorkColor = Color(0xFF2E7D32)
private val TripColor = Color(0xFF1565C0)
private val MaterialColor = Color(0xFFEF6C00)

@Composable
fun CalendarScreen(vm: MainVm, onOpenDay: (LocalDate) -> Unit) {
    var ym by remember { mutableStateOf(YearMonth.now()) }
    val work by remember(ym) { vm.workMonth(ym) }.collectAsState(emptyList())
    val trips by remember(ym) { vm.tripsMonth(ym) }.collectAsState(emptyList())
    val materials by remember(ym) { vm.materialsMonth(ym) }.collectAsState(emptyList())

    val allTodos by vm.todos.collectAsState()
    val todoDates = allTodos.filter { !it.done }.mapNotNull { it.finishDate()?.toString() }.toSet()
    val workDates = work.map { it.date }.toSet()
    val tripDates = trips.map { it.date }.toSet()
    val materialDates = materials.map { it.date }.toSet()
    val today = LocalDate.now()

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { ym = ym.minusMonths(1) }) { Icon(Icons.Default.ChevronLeft, "Previous month") }
            Text(
                "${ym.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${ym.year}",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { ym = ym.plusMonths(1) }) { Icon(Icons.Default.ChevronRight, "Next month") }
        }

        Row(Modifier.fillMaxWidth()) {
            for (d in listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")) {
                Text(d, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }

        // Monday-first grid
        val lead = ym.atDay(1).dayOfWeek.value - 1
        val cells: List<LocalDate?> = List(lead) { null } + (1..ym.lengthOfMonth()).map { ym.atDay(it) }
        val rows = cells.chunked(7)
        for (r in rows) {
            Row(Modifier.fillMaxWidth()) {
                for (i in 0 until 7) {
                    val date = r.getOrNull(i)
                    if (date == null) {
                        Spacer(Modifier.weight(1f).aspectRatio(1f))
                    } else {
                        val ds = date.toString()
                        val weekday = date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY
                        val missing = weekday && date.isBefore(today) && ds !in workDates
                        Box(
                            Modifier.weight(1f).aspectRatio(1f).padding(2.dp)
                                .then(if (date == today) Modifier.border(BorderStroke(2.dp, MaterialTheme.colorScheme.primary), CircleShape) else Modifier)
                                .clickable { onOpenDay(date) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    date.dayOfMonth.toString(),
                                    color = if (missing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = if (missing) FontWeight.Bold else FontWeight.Normal,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.height(8.dp)) {
                                    if (ds in workDates) Dot(WorkColor)
                                    if (ds in tripDates) Dot(TripColor)
                                    if (ds in materialDates) Dot(MaterialColor)
                                    if (ds in todoDates) Dot(MaterialTheme.colorScheme.tertiary)
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Dot(WorkColor); Text("Work", style = MaterialTheme.typography.labelSmall)
            Dot(TripColor); Text("Trips", style = MaterialTheme.typography.labelSmall)
            Dot(MaterialColor); Text("Materials", style = MaterialTheme.typography.labelSmall)
            Dot(MaterialTheme.colorScheme.tertiary); Text("To-do", style = MaterialTheme.typography.labelSmall)
            Text("Red = weekday missing", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }

        Spacer(Modifier.height(12.dp))
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("This month", style = MaterialTheme.typography.titleMedium)
                Text("${fmt(work.sumOf { it.hours })} h worked on ${workDates.size} days")
                Text("${fmt(trips.sumOf { it.km })} km driven in ${trips.size} trips")
                Text("${materials.size} material lines")
            }
        }
    }
}

@Composable
private fun Dot(color: Color) {
    Box(Modifier.size(6.dp).background(color, CircleShape))
}

// ---------------------------------------------------------------- day

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayScreen(vm: MainVm, date: LocalDate, onBack: () -> Unit) {
    val ds = date.toString()
    val work by remember(ds) { vm.workDay(ds) }.collectAsState(emptyList())
    val trips by remember(ds) { vm.tripsDay(ds) }.collectAsState(emptyList())
    val materials by remember(ds) { vm.materialsDay(ds) }.collectAsState(emptyList())
    val allTodos by vm.todos.collectAsState()
    val dayTodos = allTodos.filter { it.finishDate() == date }.sortedBy { it.dueAt }
    val names = rememberNames(vm)
    var dialog by remember { mutableStateOf<Any?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("${date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} $ds") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            SectionHeader("Work", "${fmt(work.sumOf { it.hours })} h") { dialog = "newWork" }
            work.forEach { w ->
                ListItem(
                    headlineContent = { Text(customerLabel(names, w.jobId.ifBlank { w.customerId }, "Work") + " · ${fmt(w.hours)} h") },
                    supportingContent = { if (w.description.isNotBlank()) Text(w.description) },
                    modifier = Modifier.clickable { dialog = w },
                )
            }
            if (work.isEmpty()) EmptyHint("Nothing logged for this day yet.")

            SectionHeader("Trips", "${fmt(trips.sumOf { it.km })} km") { dialog = "newTrip" }
            trips.forEach { TripRow(it, names, showDate = false) { dialog = it } }
            if (trips.isEmpty()) EmptyHint("No trips.")

            SectionHeader("Materials", "${materials.size}") { dialog = "newMat" }
            materials.forEach { MaterialRow(it, names, showDate = false) { dialog = it } }
            if (materials.isEmpty()) EmptyHint("No materials.")

            SectionHeader("To-do", "${dayTodos.count { !it.done }} open") { dialog = "newTodo" }
            val nowMs = System.currentTimeMillis()
            dayTodos.forEach { t -> TodoRow(t, names, nowMs, onToggle = { vm.save(t.copy(done = !t.done)) }) { dialog = t } }
            if (dayTodos.isEmpty()) EmptyHint("No to-dos for this day.")
        }
    }

    when (val d = dialog) {
        "newTodo" -> TodoDialog(vm, null, { vm.save(it); dialog = null }, null, defaultDate = date) { dialog = null }
        is Todo -> TodoDialog(vm, d, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        "newWork" -> WorkDialog(vm, null, ds, { vm.save(it); dialog = null }, null) { dialog = null }
        is WorkEntry -> WorkDialog(vm, d, ds, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        "newTrip" -> TripDialog(vm, null, ds, { vm.save(it); dialog = null }, null) { dialog = null }
        is Trip -> TripDialog(vm, d, ds, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        "newMat" -> MaterialDialog(vm, null, ds, { vm.save(it); dialog = null }, null) { dialog = null }
        is Material -> MaterialDialog(vm, d, ds, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        else -> Unit
    }
}

/** Display names keyed by id, for both jobs ("#1042 Andersson - Fuse box") and customers. */
@Composable
private fun rememberNames(vm: MainVm): Map<String, String> {
    val jobs by vm.jobs.collectAsState()
    val customers by vm.customers.collectAsState()
    return remember(jobs, customers) {
        val c = customers.associate { it.id to it.name }
        c + jobs.associate { it.id to jobLabel(it, c) }
    }
}

private fun money(d: Double) = "%.2f".format(d)

/** Name for display; [fallback] when the id is blank. */
private fun customerLabel(names: Map<String, String>, id: String, fallback: String): String =
    if (id.isBlank()) fallback else names[id] ?: "Unknown customer"

@Composable
private fun SectionHeader(title: String, summary: String, onAdd: () -> Unit) {
    Column {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(summary, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(onClick = onAdd) { Icon(Icons.Default.Add, "Add $title") }
        }
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A list entry as a card: small overline (job number), bold title, detail lines, and a value on the right. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ItemCard(
    title: String,
    overline: String? = null,
    lines: List<String> = emptyList(),
    value: String? = null,
    titleColor: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (overline != null) {
                    Text(overline, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                Text(title, style = MaterialTheme.typography.titleMedium, color = titleColor)
                lines.forEach {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (value != null) {
                Text(value, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
}

@Composable
private fun TripRow(t: Trip, names: Map<String, String>, showDate: Boolean, showJob: Boolean = true, onClick: () -> Unit) {
    val route = listOf(t.fromPlace, t.toPlace).filter { it.isNotBlank() }.joinToString(" → ").ifBlank { "Trip" }
    val details = listOfNotNull(
        if (showDate) t.date else null,
        if (showJob) t.jobId.ifBlank { t.customerId }.takeIf { it.isNotBlank() }?.let { customerLabel(names, it, "") } else null,
        t.purpose.ifBlank { null },
        if (t.source == "gps") "GPS" else null,
    ).joinToString(" · ")
    ListItem(
        headlineContent = { Text("$route · ${fmt(t.km)} km") },
        supportingContent = { if (details.isNotBlank()) Text(details) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun MaterialRow(m: Material, names: Map<String, String>, showDate: Boolean, showJob: Boolean = true, onClick: () -> Unit) {
    val ref = m.jobId.ifBlank { m.customerId }
    val details = listOfNotNull(
        if (showDate) m.date else null,
        if (m.eNumber.isNotBlank()) "E-nr ${m.eNumber}" else null,
        if (!showJob) null else if (ref.isNotBlank()) customerLabel(names, ref, "") else if (m.source == "invoice") "NEEDS JOB" else null,
        if (m.unitPrice > 0) "${money(m.quantity * m.unitPrice)} kr" else null,
        m.supplier.ifBlank { null },
    ).joinToString(" · ")
    ListItem(
        headlineContent = { Text("${m.name} · ${fmt(m.quantity)} ${m.unit}") },
        supportingContent = { if (details.isNotBlank()) Text(details) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

// ---------------------------------------------------------------- drive

@Composable
fun DriveScreen(vm: MainVm) {
    val context = LocalContext.current
    val running by TripTrackingService.running.collectAsStateWithLifecycle()
    val liveKm by TripTrackingService.km.collectAsStateWithLifecycle()
    val recent by vm.recentTrips.collectAsState()
    val trips = remember(recent) { recent.sortedWith(compareBy({ it.date }, { it.updatedAt })) } // oldest first
    val names = rememberNames(vm)
    var purpose by rememberSaveable { mutableStateOf("") }
    var tripJob by rememberSaveable { mutableStateOf("") }
    val runningJob by TripTrackingService.jobId.collectAsStateWithLifecycle()
    val allJobs by vm.jobs.collectAsState()
    var dialog by remember { mutableStateOf<Any?>(null) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) TripTrackingService.start(context, purpose, tripJob)
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp)) {
            item {
                Card(Modifier.fillMaxWidth().padding(12.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text(if (running) "Recording: ${fmt(liveKm)} km" else "GPS trip recorder",
                            style = MaterialTheme.typography.titleMedium)
                        if (running) {
                            val j = allJobs.find { it.id == runningJob }
                            Text(
                                if (j != null) "Recording to job ${jobNo(j.number)}" + if (j.title.isNotBlank()) " ${j.title}" else ""
                                else "Not linked to a job",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!running) {
                            Spacer(Modifier.height(8.dp))
                            JobPicker(vm, tripJob) { tripJob = it }
                            OutlinedTextField(
                                value = purpose, onValueChange = { purpose = it },
                                label = { Text("Purpose / customer (optional)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            )
                            Button(onClick = {
                                permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                            }) { Text("Start trip") }
                        } else {
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = { TripTrackingService.stop(context) }) { Text("Stop and save trip") }
                        }
                    }
                }
            }
            items(trips, key = { it.id }) { t -> TripRow(t, names, showDate = true) { dialog = t } }
        }
        FloatingActionButton(
            onClick = { dialog = "new" },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) { Icon(Icons.Default.Add, "Add trip manually") }
    }

    val today = LocalDate.now().toString()
    when (val d = dialog) {
        "new" -> TripDialog(vm, null, today, { vm.save(it); dialog = null }, null) { dialog = null }
        is Trip -> TripDialog(vm, d, today, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        else -> Unit
    }
}

// ---------------------------------------------------------------- materials

/** Pseudo job id for material lines that are not assigned to any job yet. */
const val NO_JOB = "none"

/** Materials overview: one row per job with its total cost. Tap a job for its lines by date. */
@Composable
fun MaterialsScreen(vm: MainVm, onOpenMaterials: (String) -> Unit) {
    val materials by vm.allMaterials.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val customers by vm.customers.collectAsState()
    var dialog by remember { mutableStateOf<Any?>(null) }
    val today = LocalDate.now().toString()

    val custNames = customers.associate { it.id to it.name }
    val byJob = materials.filter { it.jobId.isNotBlank() }.groupBy { it.jobId }
    val unassigned = materials.filter { it.jobId.isBlank() }
    val rows = jobs.filter { byJob.containsKey(it.id) }
        .sortedByDescending { j -> byJob[j.id]!!.maxOf { it.date } }
    val total = materials.sumOf { it.quantity * it.unitPrice }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp)) {
            if (materials.isEmpty()) {
                item { EmptyHint("No materials yet. Tap + to add some, or import supplier invoices.") }
            }
            if (unassigned.isNotEmpty()) {
                item {
                    ItemCard(
                        title = "No job assigned",
                        titleColor = MaterialTheme.colorScheme.error,
                        lines = listOf("${unassigned.size} lines need a job"),
                        value = "${money(unassigned.sumOf { it.quantity * it.unitPrice })} kr",
                        onClick = { onOpenMaterials(NO_JOB) },
                    )
                }
            }
            items(rows, key = { it.id }) { j ->
                val lines = byJob[j.id]!!
                val customerName = custNames[j.customerId].orEmpty()
                ItemCard(
                    overline = "${jobNo(j.number)}",
                    title = j.title.ifBlank { customerName.ifBlank { "Job" } },
                    lines = listOfNotNull(
                        customerName.takeIf { it.isNotBlank() && j.title.isNotBlank() },
                        "${lines.size} lines · last ${lines.maxOf { it.date }}",
                    ),
                    value = "${money(lines.sumOf { it.quantity * it.unitPrice })} kr",
                    onClick = { onOpenMaterials(j.id) },
                )
            }
            if (materials.isNotEmpty()) {
                item {
                    Text(
                        "Total ${money(total)} kr on ${rows.size} job" + if (rows.size == 1) "" else "s",
                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
        }
        FloatingActionButton(
            onClick = { dialog = "new" },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) { Icon(Icons.Default.Add, "Add material") }
    }

    if (dialog == "new") {
        MaterialDialog(vm, null, today, { vm.save(it); dialog = null }, null) { dialog = null }
    }
}

/** One material line with cost, customer price and the markup in effect. Internal screens only. */
@Composable
private fun CostedMaterialRow(m: Material, jobPct: Double, onClick: () -> Unit) {
    val eff = Markup.effective(m, jobPct)
    val details = listOfNotNull(
        if (m.eNumber.isNotBlank()) "E-nr ${m.eNumber}" else null,
        m.supplier.ifBlank { null },
        if (m.unitPrice > 0) "cost ${money(Markup.cost(m))} kr" else null,
        if (m.unitPrice > 0) "+${fmt(eff)}%" + if (m.markupPercent >= 0) " (set on this line)" else "" else null,
    ).joinToString(" · ")
    ListItem(
        headlineContent = { Text("${m.name} · ${fmt(m.quantity)} ${m.unit}") },
        supportingContent = { if (details.isNotBlank()) Text(details) },
        trailingContent = {
            if (m.unitPrice > 0) {
                val ex = Markup.lineTotal(m, jobPct)
                Column(horizontalAlignment = Alignment.End) {
                    Text("${money(ex)} kr")
                    Text("${money(Markup.withVat(ex))} incl. VAT", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** Material lines for one job (or the unassigned ones), grouped under each date. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JobMaterialsScreen(vm: MainVm, jobId: String, onBack: () -> Unit) {
    val materials by vm.allMaterials.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val customers by vm.customers.collectAsState()
    val names = rememberNames(vm)
    var dialog by remember { mutableStateOf<Any?>(null) }
    val today = LocalDate.now().toString()

    val custNames = customers.associate { it.id to it.name }
    val unassigned = jobId == NO_JOB
    val job = jobs.find { it.id == jobId }
    val lines = materials.filter { if (unassigned) it.jobId.isBlank() else it.jobId == jobId }
    val byDate = lines.sortedBy { it.updatedAt }.groupBy { it.date }.toSortedMap()
    val title = when {
        unassigned -> "No job assigned"
        job != null -> jobLabel(job, custNames)
        else -> "Materials"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { dialog = "new" }) { Icon(Icons.Default.Add, "Add material") }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp)) {
            item {
                val pct = if (job != null && job.markupPercent >= 0) job.markupPercent else vm.prefs.defaultMarkup.toDouble()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        "Cost ${money(lines.sumOf { Markup.cost(it) })} kr · ${lines.size} lines",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!unassigned) {
                        Text(
                            "Customer price ${money(lines.sumOf { Markup.lineTotal(it, pct) })} kr ex VAT · " +
                                "${money(Markup.withVat(lines.sumOf { Markup.lineTotal(it, pct) }))} kr incl. 25% VAT (${fmt(pct)}% markup)",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (unassigned) {
                item {
                    Text(
                        "Tap a line and choose a job to move it.",
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (lines.isEmpty()) item { EmptyHint("No materials.") }
            byDate.forEach { (date, dayLines) ->
                item(key = "h-$date") {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
                        Text(date, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f))
                        val dayPct = if (job != null && job.markupPercent >= 0) job.markupPercent else vm.prefs.defaultMarkup.toDouble()
                        Text(
                            if (unassigned) "${money(dayLines.sumOf { Markup.cost(it) })} kr"
                            else "${money(dayLines.sumOf { Markup.cost(it) })} → ${money(dayLines.sumOf { Markup.lineTotal(it, dayPct) })} kr",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                items(dayLines, key = { it.id }) { m ->
                    if (unassigned) {
                        MaterialRow(m, names, showDate = false, showJob = true) { dialog = m }
                    } else {
                        val pct = if (job != null && job.markupPercent >= 0) job.markupPercent else vm.prefs.defaultMarkup.toDouble()
                        CostedMaterialRow(m, pct) { dialog = m }
                    }
                }
            }
        }
    }

    when (val d = dialog) {
        "new" -> MaterialDialog(vm, null, today, { vm.save(it); dialog = null }, null,
            defaultJobId = if (unassigned) "" else jobId) { dialog = null }
        is Material -> MaterialDialog(vm, d, today, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        else -> Unit
    }
}

// ---------------------------------------------------------------- jobs

@Composable
fun JobsScreen(vm: MainVm, onOpenJob: (String) -> Unit) {
    val jobs by vm.jobs.collectAsState()
    val customers by vm.customers.collectAsState()
    val work by vm.allWork.collectAsState()
    val materials by vm.allMaterials.collectAsState()
    val invoiceJobs by vm.invoiceJobs.collectAsState()
    LaunchedEffect(Unit) { vm.refreshInvoiceBadge() } // brings the invoice lines per job up to date
    val addedFromInvoices = remember(materials) { materials.filter { !it.deleted && it.source.startsWith("inv:") }.map { it.source }.toSet() }
    var showFinished by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<Any?>(null) }

    val custNames = customers.associate { it.id to it.name }
    val hoursByJob = work.groupBy { it.jobId }.mapValues { (_, v) -> v.sumOf { it.hours } }
    val costByJob = materials.groupBy { it.jobId }.mapValues { (_, v) -> v.sumOf { it.quantity * it.unitPrice } }
    val ongoing = jobs.filter { !it.finished }
    val finished = jobs.filter { it.finished }

    @Composable
    fun row(j: Job) {
        val cost = costByJob[j.id] ?: 0.0
        val customerName = custNames[j.customerId].orEmpty()
        val inv = invoiceJobs[j.id]
        val notAdded = inv?.keys?.count { "inv:$it:${j.id}" !in addedFromInvoices } ?: 0
        ItemCard(
            overline = "${jobNo(j.number)}",
            title = j.title.ifBlank { customerName.ifBlank { "Job" } },
            lines = listOfNotNull(
                customerName.takeIf { it.isNotBlank() && j.title.isNotBlank() },
                if (cost > 0) "Materials ${money(cost)} kr" else null,
                if (inv != null && inv.lines > 0) {
                    "Supplier invoices ${money(inv.totalOre / 100.0)} kr" + if (notAdded > 0) " \u00b7 $notAdded to add to materials" else ""
                } else null,
            ),
            value = "${fmt(hoursByJob[j.id] ?: 0.0)} h",
            onClick = { onOpenJob(j.id) },
        )
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp)) {
            items(ongoing, key = { it.id }) { row(it) }
            if (finished.isNotEmpty()) {
                item {
                    TextButton(onClick = { showFinished = !showFinished }, modifier = Modifier.padding(start = 8.dp)) {
                        Text(if (showFinished) "Hide finished (${finished.size})" else "Show finished (${finished.size})")
                    }
                }
                if (showFinished) items(finished, key = { it.id }) { row(it) }
            }
        }
        if (jobs.isEmpty()) {
            Text("No jobs yet", Modifier.align(Alignment.BottomStart).padding(start = 20.dp, bottom = 32.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FloatingActionButton(
            onClick = { dialog = "newJob" },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) { Icon(Icons.Default.Add, "Add job") }
    }

    when (val d = dialog) {
        "newJob" -> JobDialog(vm, null, { vm.save(it); dialog = null }, null) { dialog = null }
        else -> Unit
    }
}

// ---------------------------------------------------------------- job overview

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JobDetailScreen(vm: MainVm, jobId: String, onBack: () -> Unit, onOpenMaterials: (String) -> Unit) {
    val context = LocalContext.current
    val jobs by vm.jobs.collectAsState()
    val jobsLoaded by vm.jobsLoaded.collectAsState()
    val customers by vm.customers.collectAsState()
    val allWork by vm.allWork.collectAsState()
    val allTrips by vm.allTrips.collectAsState()
    val allMaterials by vm.allMaterials.collectAsState()
    val allTodos by vm.todos.collectAsState()
    val names = rememberNames(vm)
    var dialog by remember { mutableStateOf<Any?>(null) }
    var shareMenu by remember { mutableStateOf(false) }

    val job = jobs.find { it.id == jobId }
    if (job == null) {
        // Deleted (or not loaded yet): go back once we are sure, and meanwhile show the page colour.
        LaunchedEffect(jobsLoaded, jobs) {
            if (jobsLoaded) {
                kotlinx.coroutines.delay(300)
                if (vm.jobs.value.none { it.id == jobId }) onBack()
            }
        }
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }

    val customer = customers.find { it.id == job.customerId }
    val work = allWork.filter { it.jobId == jobId }.sortedWith(compareBy({ it.date }, { it.updatedAt }))
    val trips = allTrips.filter { it.jobId == jobId }.sortedWith(compareBy({ it.date }, { it.updatedAt }))
    val materials = allMaterials.filter { it.jobId == jobId }.sortedWith(compareBy({ it.date }, { it.updatedAt }))
    val todos = allTodos.filter { it.jobId == jobId }.sortedWith(compareBy({ it.done }, { if (it.finishBy.isBlank()) 1 else 0 }, { it.finishBy }, { it.dueAt }))
    val cost = materials.sumOf { Markup.cost(it) }
    val markupPct = if (job.markupPercent >= 0) job.markupPercent else vm.prefs.defaultMarkup.toDouble()
    val customerPrice = materials.sumOf { Markup.lineTotal(it, markupPct) }
    val now = System.currentTimeMillis()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Job ${jobNo(job.number)}") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    Box {
                        IconButton(onClick = { shareMenu = true }) { Icon(Icons.Default.Share, "Share or export") }
                        DropdownMenu(expanded = shareMenu, onDismissRequest = { shareMenu = false }) {
                            DropdownMenuItem(text = { Text("Share job summary (PDF)") }, enabled = job.number > 0, onClick = {
                                shareMenu = false
                                val data = JobExportData(job, customer, work, trips, materials, markupPct,
                                    (if (job.hourlyRate >= 0) job.hourlyRate else vm.prefs.hourlyRate.toDouble()), (if (job.ratePer10Km >= 0) job.ratePer10Km else vm.prefs.ratePer10Km.toDouble()), (if (job.calloutFee >= 0) job.calloutFee else vm.prefs.calloutFee.toDouble()))
                                JobExport.share(context, JobExport.pdf(context, data), "application/pdf", "Job ${jobNo(job.number)}")
                            })
                            DropdownMenuItem(text = { Text("Share materials (CSV)") }, enabled = job.number > 0, onClick = {
                                shareMenu = false
                                val data = JobExportData(job, customer, work, trips, materials, markupPct,
                                    (if (job.hourlyRate >= 0) job.hourlyRate else vm.prefs.hourlyRate.toDouble()), (if (job.ratePer10Km >= 0) job.ratePer10Km else vm.prefs.ratePer10Km.toDouble()), (if (job.calloutFee >= 0) job.calloutFee else vm.prefs.calloutFee.toDouble()))
                                JobExport.share(context, JobExport.csv(context, data), "text/csv", "Job ${jobNo(job.number)} materials")
                            })
                        }
                    }
                    IconButton(onClick = { dialog = "editJob" }) { Icon(Icons.Default.Edit, "Edit job") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 32.dp),
        ) {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text(job.title.ifBlank { "Job ${jobNo(job.number)}" }, style = MaterialTheme.typography.titleLarge)
                    if (job.reference.isNotBlank()) {
                        Text("Reference: ${job.reference}", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val serverOn = vm.prefs.serverUrl.isNotBlank()
                    val (numText, numOk) = when {
                        job.number <= 0 -> "Waiting for the server to assign a number. Don't use it with a supplier yet." to false
                        serverOn -> "\u2713 Number confirmed by server" to true
                        else -> "Local number (no server set up)" to false
                    }
                    Text(
                        numText,
                        color = if (numOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    if (job.number <= 0 && serverOn) {
                        val scope = rememberCoroutineScope()
                        var busy by remember { mutableStateOf(false) }
                        var err by remember { mutableStateOf<String?>(null) }
                        TextButton(enabled = !busy, onClick = {
                            busy = true
                            scope.launch { err = vm.syncNow(); busy = false }
                        }) { Text(if (busy) "Syncing\u2026" else "Sync now") }
                        err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                    Text(
                        if (job.finished) "Finished" else "Ongoing",
                        color = if (job.finished) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    if (customer != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(customer.name, style = MaterialTheme.typography.titleMedium)
                        if (customer.contactPerson.isNotBlank()) Text(customer.contactPerson)
                        val place = listOf(customer.address, listOf(customer.postalCode, customer.city).filter { it.isNotBlank() }.joinToString(" "))
                            .filter { it.isNotBlank() }.joinToString(", ")
                        if (place.isNotBlank()) Text(place)
                        if (customer.propertyId.isNotBlank()) Text("Property: ${customer.propertyId}")
                        if (customer.orgNumber.isNotBlank()) Text("ID: ${customer.orgNumber}")
                        Row {
                            if (customer.phone.isNotBlank()) {
                                TextButton(onClick = {
                                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + customer.phone)))
                                }) { Text("Call ${customer.phone}") }
                            }
                            if (customer.email.isNotBlank()) {
                                TextButton(onClick = {
                                    context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + customer.email)))
                                }) { Text("Email") }
                            }
                        }
                        if (customer.notes.isNotBlank()) Text(customer.notes, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Text("No customer set. Tap the pencil to choose one.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Stat("Hours", fmt(work.sumOf { it.hours }))
                    Stat("Driven", fmt(trips.sumOf { it.km }) + " km")
                    Stat("Materials", money(cost) + " kr")
                }
            }
            run {
                val d = JobExportData(job, customer, work, trips, materials, markupPct,
                    (if (job.hourlyRate >= 0) job.hourlyRate else vm.prefs.hourlyRate.toDouble()), (if (job.ratePer10Km >= 0) job.ratePer10Km else vm.prefs.ratePer10Km.toDouble()), (if (job.calloutFee >= 0) job.calloutFee else vm.prefs.calloutFee.toDouble()))
                if (d.totalExVat > 0) {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Text("To invoice", style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(8.dp))
                            @Composable
                            fun line(label: String, amount: Double, bold: Boolean = false) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(label, fontWeight = if (bold) androidx.compose.ui.text.font.FontWeight.Bold else null)
                                    Text("${money(amount)} kr", fontWeight = if (bold) androidx.compose.ui.text.font.FontWeight.Bold else null)
                                }
                            }
                            if (d.labour > 0) line("Work (${fmt(work.sumOf { it.hours })} h)", d.labour)
                            if (d.driving > 0) line("Driving (${fmt(trips.sumOf { it.km })} km)", d.driving)
                            if (d.callouts > 0) line("Call-out fee (${work.count { it.callout }})", d.callouts)
                            if (d.materialsTotal > 0) line("Materials", d.materialsTotal)
                            Spacer(Modifier.height(4.dp))
                            line("Total ex VAT", d.totalExVat, bold = true)
                            line("Total incl. 25% VAT", Markup.withVat(d.totalExVat), bold = true)
                            if (d.labour <= 0 && work.isNotEmpty()) {
                                Text("No hourly rate on this job. Edit the job to set one.", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
            if (materials.isNotEmpty()) {
                val profit = customerPrice - cost
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Materials (only you see this)", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Stat("Cost", money(cost) + " kr")
                            Stat("Customer price", money(customerPrice) + " kr")
                            Stat("Profit", money(profit) + " kr")
                        }
                        if (customerPrice > 0) {
                            Text(
                                "Customer price incl. 25% VAT: ${money(Markup.withVat(customerPrice))} kr",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            Text(
                                "Margin ${fmt(Math.round(profit / customerPrice * 1000.0) / 10.0)}% of the customer price. Job markup ${fmt(markupPct)}%.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
            }

            JobInvoiceCard(vm, job)

            SectionHeader("Work", "${fmt(work.sumOf { it.hours })} h") { dialog = "newWork" }
            work.forEach { w ->
                ListItem(
                    headlineContent = { Text("${w.date} · ${fmt(w.hours)} h") },
                    supportingContent = { if (w.description.isNotBlank()) Text(w.description) },
                    modifier = Modifier.clickable { dialog = w },
                )
            }
            if (work.isEmpty()) EmptyHint("No hours logged on this job.")

            SectionHeader("Trips", "${fmt(trips.sumOf { it.km })} km") { dialog = "newTrip" }
            trips.forEach { t -> TripRow(t, names, showDate = true, showJob = false) { dialog = t } }
            if (trips.isEmpty()) EmptyHint("No trips.")

            SectionHeader("Materials", "${money(cost)} kr") { dialog = "newMat" }
            if (materials.isEmpty()) {
                EmptyHint("No materials.")
            } else {
                ListItem(
                    headlineContent = { Text("${materials.size} lines, ${money(cost)} kr") },
                    supportingContent = { Text("Tap to see them by date") },
                    modifier = Modifier.clickable { onOpenMaterials(jobId) },
                )
            }

            SectionHeader("To-do", "${todos.count { !it.done }} open") { dialog = "newTodo" }
            todos.forEach { t -> TodoRow(t, names, now, showJob = false, onToggle = { vm.save(t.copy(done = !t.done)) }) { dialog = t } }
            if (todos.isEmpty()) EmptyHint("No to-dos for this job.")

            Spacer(Modifier.height(24.dp))
            if (job.finished) {
                OutlinedButton(
                    onClick = { vm.save(job.copy(finished = false)) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) { Text("Reopen job") }
            } else {
                Button(
                    onClick = { vm.save(job.copy(finished = true)) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) { Text("Mark job as finished") }
            }
        }
    }

    val today = LocalDate.now().toString()
    when (val d = dialog) {
        "editJob" -> JobDialog(
            vm, job, { vm.save(it); dialog = null }, { vm.delete(job); dialog = null },
        ) { dialog = null }
        "newWork" -> WorkDialog(vm, null, today, { vm.save(it); dialog = null }, null, defaultJobId = jobId) { dialog = null }
        is WorkEntry -> WorkDialog(vm, d, d.date, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        "newTrip" -> TripDialog(vm, null, today, { vm.save(it); dialog = null }, null, defaultJobId = jobId) { dialog = null }
        is Trip -> TripDialog(vm, d, today, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        "newMat" -> MaterialDialog(vm, null, today, { vm.save(it); dialog = null }, null, defaultJobId = jobId) { dialog = null }
        is Material -> MaterialDialog(vm, d, today, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        "newTodo" -> TodoDialog(vm, null, { vm.save(it); dialog = null }, null, defaultJobId = jobId) { dialog = null }
        is Todo -> TodoDialog(vm, d, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null }) { dialog = null }
        else -> Unit
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------------------------------------------------------------- customers

@Composable
fun CustomersScreen(vm: MainVm) {
    val customers by vm.customers.collectAsState()
    val jobs by vm.jobs.collectAsState()
    val work by vm.allWork.collectAsState()
    var showFinished by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<Any?>(null) }

    val hoursBy = work.groupBy { it.customerId }.mapValues { (_, v) -> v.sumOf { it.hours } }
    val ongoingJobsBy = jobs.filter { !it.finished }.groupBy { it.customerId }.mapValues { it.value.size }
    val ongoing = customers.filter { !it.finished }
    val finished = customers.filter { it.finished }

    @Composable
    fun row(c: Customer) {
        val place = listOf(c.address, listOf(c.postalCode, c.city).filter { it.isNotBlank() }.joinToString(" "))
            .filter { it.isNotBlank() }.joinToString(", ")
        val openJobs = ongoingJobsBy[c.id] ?: 0
        ItemCard(
            title = c.name,
            lines = listOfNotNull(
                place.takeIf { it.isNotBlank() },
                listOf(c.contactPerson, c.phone).filter { it.isNotBlank() }.joinToString(" · ").takeIf { it.isNotBlank() },
                if (openJobs > 0) "$openJobs ongoing job" + if (openJobs > 1) "s" else "" else null,
            ),
            value = "${fmt(hoursBy[c.id] ?: 0.0)} h",
            onClick = { dialog = c },
        )
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp)) {
            items(ongoing, key = { it.id }) { row(it) }
            if (finished.isNotEmpty()) {
                item {
                    TextButton(onClick = { showFinished = !showFinished }, modifier = Modifier.padding(start = 8.dp)) {
                        Text(if (showFinished) "Hide inactive (${finished.size})" else "Show inactive (${finished.size})")
                    }
                }
                if (showFinished) items(finished, key = { it.id }) { row(it) }
            }
        }
        if (customers.isEmpty()) {
            Text("No customers yet", Modifier.align(Alignment.BottomStart).padding(start = 20.dp, bottom = 32.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FloatingActionButton(
            onClick = { dialog = "new" },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) { Icon(Icons.Default.Add, "Add customer") }
    }

    when (val d = dialog) {
        "new" -> CustomerDialog(null, { vm.save(it); dialog = null }, null) { dialog = null }
        is Customer -> CustomerDialog(
            d, { vm.save(it); dialog = null }, { vm.delete(d); dialog = null },
            ongoingJobs = jobs.count { it.customerId == d.id && !it.finished },
        ) { dialog = null }
        else -> Unit
    }
}

// ---------------------------------------------------------------- settings

@Composable
fun SettingsScreen(vm: MainVm, onOpenAdmin: () -> Unit) {
    val context = LocalContext.current
    val prefs = vm.prefs

    var hour by remember { mutableStateOf(prefs.reminderHour.toString()) }
    var minute by remember { mutableStateOf(prefs.reminderMinute.toString().padStart(2, '0')) }
    var markup by remember { mutableStateOf(fmt(prefs.defaultMarkup.toDouble())) }
    var hourly by remember { mutableStateOf(fmt(prefs.hourlyRate.toDouble())) }
    var per10 by remember { mutableStateOf(fmt(prefs.ratePer10Km.toDouble())) }
    var callout by remember { mutableStateOf(fmt(prefs.calloutFee.toDouble())) }
    var status by remember { mutableStateOf("") }

    fun saveAll() {
        val newMarkup = markup.toNum()?.takeIf { it >= 0 }?.toFloat() ?: prefs.defaultMarkup
        val newHourly = hourly.toNum()?.takeIf { it >= 0 }?.toFloat() ?: prefs.hourlyRate
        val newPer10 = per10.toNum()?.takeIf { it >= 0 }?.toFloat() ?: prefs.ratePer10Km
        val newCallout = callout.toNum()?.takeIf { it >= 0 }?.toFloat() ?: prefs.calloutFee
        if (newMarkup != prefs.defaultMarkup || newHourly != prefs.hourlyRate ||
            newPer10 != prefs.ratePer10Km || newCallout != prefs.calloutFee) {
            // Jobs still following a default keep the old value; only new jobs get the new rates.
            vm.freezeJobs(prefs.defaultMarkup.toDouble(), prefs.hourlyRate.toDouble(),
                prefs.ratePer10Km.toDouble(), prefs.calloutFee.toDouble())
        }
        prefs.defaultMarkup = newMarkup
        prefs.hourlyRate = newHourly
        prefs.ratePer10Km = newPer10
        prefs.calloutFee = newCallout
        val h = hour.toIntOrNull()?.coerceIn(0, 23) ?: prefs.reminderHour
        val m = minute.toIntOrNull()?.coerceIn(0, 59) ?: prefs.reminderMinute
        prefs.reminderHour = h
        prefs.reminderMinute = m
        ReminderScheduler.schedule(context, h, m, replace = true)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Daily reminder", style = MaterialTheme.typography.titleMedium)
        Text("Weekdays, only if no work is logged for the day.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            OutlinedTextField(hour, { hour = it.take(2) }, label = { Text("Hour") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
            OutlinedTextField(minute, { minute = it.take(2) }, label = { Text("Minute") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
        }

        Spacer(Modifier.height(16.dp))
        Text("Material markup", style = MaterialTheme.typography.titleMedium)
        Text(
            "Added to material prices in everything you share with customers. Each job can override it. Never shown to customers.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            markup, { markup = it }, label = { Text("Default markup (%)") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )

        Spacer(Modifier.height(16.dp))
        Text("Rates (ex VAT)", style = MaterialTheme.typography.titleMedium)
        Text(
            "Each new job copies these rates (and the markup) when it is created and keeps them, so changing them here never changes old jobs. A job's rates can be edited on the job.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for ((label, value, set) in listOf(
            Triple("Hourly rate (kr/h)", hourly, { v: String -> hourly = v }),
            Triple("Driving (kr per 10 km)", per10, { v: String -> per10 = v }),
            Triple("Call-out fee (kr per visit)", callout, { v: String -> callout = v }),
        )) {
            OutlinedTextField(
                value, set, label = { Text(label) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
            Button(onClick = { saveAll(); status = "Saved" }) { Text("Save") }
        }
        if (status.isNotEmpty()) Text(status, Modifier.padding(top = 8.dp))

        Spacer(Modifier.height(24.dp))
        Text("Admin", style = MaterialTheme.typography.titleMedium)
        Text("Server connection, token and server updates.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { saveAll(); onOpenAdmin() }, modifier = Modifier.padding(top = 8.dp)) { Text("Open Admin") }
    }
}

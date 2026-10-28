package com.bikenfc.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.*
import org.json.JSONArray
import org.json.JSONObject

data class OilChangeRecord(
    val id: String = UUID.randomUUID().toString(),
    val odometerKm: Int,
    val timestampMs: Long = System.currentTimeMillis(),
    val notes: String = ""
)

enum class OilHealthStatus {
    GOOD,
    DUE_SOON,
    OVERDUE
}

data class OilStatusInfo(
    val status: OilHealthStatus,
    val remainingKm: Int,
    val remainingDays: Int,
    val nextDueOdometerKm: Int,
    val nextDueDateMs: Long,
    val distanceDrivenSinceChangeKm: Int
)

object OilCalculator {
    fun parseOdometerResponse(response: String): Int? {
        val trimmed = response.trim()
        if (trimmed.startsWith("ERR ")) return null
        if (!trimmed.startsWith("OK GETODO ")) return null
        val valueStr = trimmed.removePrefix("OK GETODO ").trim()
        val firstWord = valueStr.split(' ').firstOrNull() ?: valueStr
        return firstWord.toIntOrNull()
    }

    fun calculateStatus(
        currentOdometerKm: Int,
        intervalKm: Int,
        intervalMonths: Int,
        lastRecord: OilChangeRecord?,
        nowMs: Long = System.currentTimeMillis()
    ): OilStatusInfo {
        val baseOdometer = lastRecord?.odometerKm ?: currentOdometerKm
        val baseTimeMs = lastRecord?.timestampMs ?: nowMs

        val nextDueOdometer = baseOdometer + intervalKm

        val cal = Calendar.getInstance().apply {
            timeInMillis = baseTimeMs
            add(Calendar.MONTH, intervalMonths)
        }
        val nextDueDateMs = cal.timeInMillis

        val distanceDriven = (currentOdometerKm - baseOdometer).coerceAtLeast(0)
        val remainingKm = nextDueOdometer - currentOdometerKm
        val remainingDays = ((nextDueDateMs - nowMs) / (1000 * 60 * 60 * 24)).toInt()

        val status = when {
            remainingKm <= 0 || remainingDays <= 0 -> OilHealthStatus.OVERDUE
            remainingKm <= 300 || remainingDays <= 7 -> OilHealthStatus.DUE_SOON
            else -> OilHealthStatus.GOOD
        }

        return OilStatusInfo(
            status = status,
            remainingKm = remainingKm,
            remainingDays = remainingDays,
            nextDueOdometerKm = nextDueOdometer,
            nextDueDateMs = nextDueDateMs,
            distanceDrivenSinceChangeKm = distanceDriven
        )
    }

    fun formatDate(timestampMs: Long): String {
        val sdf = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
        return sdf.format(Date(timestampMs))
    }

    fun formatDateTime(timestampMs: Long): String {
        if (timestampMs <= 0L) return "Not updated yet"
        val sdf = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
        return sdf.format(Date(timestampMs))
    }
}

class OilTrackerRepository(private val context: Context) {
    private var currentScope: String = "global"
    private var prefs: SharedPreferences =
        context.getSharedPreferences("oil_tracker_prefs_$currentScope", Context.MODE_PRIVATE)

    private val currentOdometerKmState = mutableIntStateOf(prefs.getInt(KEY_CURRENT_ODOMETER, 0))
    private val lastOdometerUpdateMsState = mutableLongStateOf(prefs.getLong(KEY_LAST_ODOMETER_UPDATE_MS, 0L))

    fun setDeviceScope(deviceAddressOrName: String?) {
        val newScope = deviceAddressOrName?.trim()?.lowercase()?.replace(":", "")?.replace(" ", "_")
            ?.takeIf { it.isNotBlank() } ?: "global"
        if (currentScope == newScope) return

        currentScope = newScope
        prefs = context.getSharedPreferences("oil_tracker_prefs_$currentScope", Context.MODE_PRIVATE)

        // Reload Compose state for new device scope
        currentOdometerKmState.intValue = prefs.getInt(KEY_CURRENT_ODOMETER, 0)
        lastOdometerUpdateMsState.longValue = prefs.getLong(KEY_LAST_ODOMETER_UPDATE_MS, 0L)
    }

    var currentOdometerKm: Int
        get() = currentOdometerKmState.intValue
        set(value) {
            val changed = currentOdometerKmState.intValue != value
            currentOdometerKmState.intValue = value
            prefs.edit().putInt(KEY_CURRENT_ODOMETER, value).apply()
            if (changed || lastOdometerUpdateMs == 0L) {
                lastOdometerUpdateMs = System.currentTimeMillis()
            }
        }

    var lastOdometerUpdateMs: Long
        get() = lastOdometerUpdateMsState.longValue
        set(value) {
            lastOdometerUpdateMsState.longValue = value
            prefs.edit().putLong(KEY_LAST_ODOMETER_UPDATE_MS, value).apply()
        }

    var intervalKm: Int
        get() = prefs.getInt(KEY_INTERVAL_KM, 2000)
        set(value) = prefs.edit().putInt(KEY_INTERVAL_KM, value).apply()

    var intervalMonths: Int
        get() = prefs.getInt(KEY_INTERVAL_MONTHS, 2)
        set(value) = prefs.edit().putInt(KEY_INTERVAL_MONTHS, value).apply()

    fun getRecords(): List<OilChangeRecord> {
        val jsonStr = prefs.getString(KEY_RECORDS_JSON, null) ?: return emptyList()
        val list = mutableListOf<OilChangeRecord>()
        try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    OilChangeRecord(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        odometerKm = obj.getInt("odometerKm"),
                        timestampMs = obj.getLong("timestampMs"),
                        notes = obj.optString("notes", "")
                    )
                )
            }
        } catch (_: Exception) {}
        return list.sortedByDescending { it.timestampMs }
    }

    fun addRecord(record: OilChangeRecord) {
        val records = getRecords().toMutableList()
        records.add(record)
        saveRecords(records)
        if (record.odometerKm > currentOdometerKm) {
            currentOdometerKm = record.odometerKm
        }
    }

    fun deleteRecord(id: String) {
        val allRecords = getRecords()
        val target = allRecords.find { it.id == id } ?: return
        val remaining = allRecords.filterNot { it.id == id }
        saveRecords(remaining)

        if (target.odometerKm >= currentOdometerKm) {
            val maxRemaining = remaining.maxOfOrNull { it.odometerKm }
            if (maxRemaining != null) {
                currentOdometerKm = maxRemaining
            }
        }
    }

    private fun saveRecords(records: List<OilChangeRecord>) {
        val array = JSONArray()
        records.forEach { record ->
            val obj = JSONObject().apply {
                put("id", record.id)
                put("odometerKm", record.odometerKm)
                put("timestampMs", record.timestampMs)
                put("notes", record.notes)
            }
            array.put(obj)
        }
        prefs.edit().putString(KEY_RECORDS_JSON, array.toString()).apply()
    }

    companion object {
        private const val KEY_CURRENT_ODOMETER = "current_odometer"
        private const val KEY_LAST_ODOMETER_UPDATE_MS = "last_odometer_update_ms"
        private const val KEY_INTERVAL_KM = "interval_km"
        private const val KEY_INTERVAL_MONTHS = "interval_months"
        private const val KEY_RECORDS_JSON = "records_json"
    }
}

@Composable
fun OilTrackerScreen(
    repository: OilTrackerRepository,
    deviceName: String,
    connected: Boolean,
    onUpdateOdometerOnEsp32: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val currentOdometer = repository.currentOdometerKm
    val lastUpdateMs = repository.lastOdometerUpdateMs
    var intervalKm by remember { mutableIntStateOf(repository.intervalKm) }
    var intervalMonths by remember { mutableIntStateOf(repository.intervalMonths) }
    var records by remember { mutableStateOf(repository.getRecords()) }

    var showUpdateOdometerDialog by remember { mutableStateOf(false) }
    var showSetIntervalDialog by remember { mutableStateOf(false) }
    var showAddRecordDialog by remember { mutableStateOf(false) }

    val lastRecord = records.firstOrNull()
    val statusInfo = remember(currentOdometer, intervalKm, intervalMonths, lastRecord) {
        OilCalculator.calculateStatus(currentOdometer, intervalKm, intervalMonths, lastRecord)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        ConnectionChip(deviceName, connected)

        // --- Current Odometer Card ---
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Speed, null, tint = BrandRed)
                        Text("Current Odometer", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = { showUpdateOdometerDialog = true }) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit Odometer", tint = BrandRed)
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "%,d km".format(currentOdometer),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Schedule, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = "Last updated: ${OilCalculator.formatDateTime(lastUpdateMs)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                OutlinedButton(
                    onClick = { showUpdateOdometerDialog = true },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Edit, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Update Current Odometer")
                }
            }
        }

        // --- Oil Health & Replacement Status Card ---
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Oil Change Status", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    IconButton(onClick = { showSetIntervalDialog = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Interval Settings", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                // Status Badge
                val (statusBg, statusFg, statusText, statusIcon) = when (statusInfo.status) {
                    OilHealthStatus.GOOD -> Quad(OkSoft, Ok, "Oil Status Good", Icons.Default.CheckCircle)
                    OilHealthStatus.DUE_SOON -> Quad(Color(0xFFFFF3E0), Color(0xFFE65100), "Change Oil Soon", Icons.Default.Warning)
                    OilHealthStatus.OVERDUE -> Quad(BrandRedSoft, BrandRed, "Replace Oil Now!", Icons.Default.Error)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(statusBg)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(statusIcon, null, tint = statusFg, modifier = Modifier.size(20.dp))
                    Text(statusText, color = statusFg, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyLarge)
                }

                // Progress Bar
                val progressFraction = if (intervalKm > 0) {
                    (statusInfo.distanceDrivenSinceChangeKm.toFloat() / intervalKm.toFloat()).coerceIn(0f, 1f)
                } else 0f

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Driven since last change", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("%,d / %,d km".format(statusInfo.distanceDrivenSinceChangeKm, intervalKm), fontWeight = FontWeight.Bold)
                    }
                    LinearProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                        color = if (statusInfo.status == OilHealthStatus.OVERDUE) BrandRed else if (statusInfo.status == OilHealthStatus.DUE_SOON) Color(0xFFE65100) else Ok,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Next Due Info
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Next Due Odometer", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("%,d km".format(statusInfo.nextDueOdometerKm), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (statusInfo.remainingKm >= 0) "%,d km remaining".format(statusInfo.remainingKm)
                            else "%,d km overdue".format(-statusInfo.remainingKm),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (statusInfo.remainingKm < 0) BrandRed else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Column(horizontalAlignment = Alignment.End) {
                        Text("Next Due Date", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(OilCalculator.formatDate(statusInfo.nextDueDateMs), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (statusInfo.remainingDays >= 0) "%d days remaining".format(statusInfo.remainingDays)
                            else "%d days overdue".format(-statusInfo.remainingDays),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (statusInfo.remainingDays < 0) BrandRed else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                OutlinedButton(
                    onClick = { showSetIntervalDialog = true },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Tune, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Set Replacement Interval (%d km / %d mo)".format(intervalKm, intervalMonths))
                }
            }
        }

        // --- Oil Change Action & History Card ---
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Oil Change Log", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                Button(
                    onClick = { showAddRecordDialog = true },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed)
                ) {
                    Icon(Icons.Default.Add, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Record New Oil Change", fontWeight = FontWeight.Bold)
                }

                if (records.isEmpty()) {
                    Text(
                        "No oil change records logged yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    Text("History", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    records.forEachIndexed { index, record ->
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("%,d km".format(record.odometerKm), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                                Text(OilCalculator.formatDate(record.timestampMs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (record.notes.isNotBlank()) {
                                    Text(record.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                                }
                            }
                            IconButton(onClick = {
                                repository.deleteRecord(record.id)
                                records = repository.getRecords()
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete Record", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Dialogs ---

    if (showUpdateOdometerDialog) {
        var textValue by remember { mutableStateOf(currentOdometer.toString()) }
        AlertDialog(
            onDismissRequest = { showUpdateOdometerDialog = false },
            title = { Text("Update Current Odometer") },
            text = {
                OutlinedTextField(
                    value = textValue,
                    onValueChange = { textValue = it.filter { c -> c.isDigit() } },
                    label = { Text("Current Odometer (km)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val newKm = textValue.toIntOrNull() ?: currentOdometer
                        repository.currentOdometerKm = newKm
                        onUpdateOdometerOnEsp32?.invoke(newKm)
                        showUpdateOdometerDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed)
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpdateOdometerDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showSetIntervalDialog) {
        var kmText by remember { mutableStateOf(intervalKm.toString()) }
        var monthText by remember { mutableStateOf(intervalMonths.toString()) }

        AlertDialog(
            onDismissRequest = { showSetIntervalDialog = false },
            title = { Text("Oil Replacement Interval") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Set how often oil should be replaced based on distance and time period.", style = MaterialTheme.typography.bodySmall)

                    OutlinedTextField(
                        value = kmText,
                        onValueChange = { kmText = it.filter { c -> c.isDigit() } },
                        label = { Text("Distance Interval (km)") },
                        placeholder = { Text("e.g. 2000") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // Quick KM presets
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        listOf(1500, 2000, 3000, 4000).forEach { km ->
                            FilterChip(
                                selected = kmText == km.toString(),
                                onClick = { kmText = km.toString() },
                                label = { Text("${km}k") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = monthText,
                        onValueChange = { monthText = it.filter { c -> c.isDigit() } },
                        label = { Text("Time Period Interval (months)") },
                        placeholder = { Text("e.g. 2") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // Quick Month presets
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        listOf(1, 2, 3, 6).forEach { mo ->
                            FilterChip(
                                selected = monthText == mo.toString(),
                                onClick = { monthText = mo.toString() },
                                label = { Text("${mo} mo") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val newKm = kmText.toIntOrNull() ?: intervalKm
                        val newMonths = monthText.toIntOrNull() ?: intervalMonths
                        intervalKm = newKm.coerceAtLeast(100)
                        intervalMonths = newMonths.coerceAtLeast(1)
                        repository.intervalKm = intervalKm
                        repository.intervalMonths = intervalMonths
                        showSetIntervalDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed)
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSetIntervalDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showAddRecordDialog) {
        val context = LocalContext.current
        var odoText by remember { mutableStateOf(currentOdometer.toString()) }
        var notesText by remember { mutableStateOf("") }
        var useTodayDate by remember { mutableStateOf(true) }
        var selectedTimestampMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

        val calendar = remember(selectedTimestampMs) {
            Calendar.getInstance().apply { timeInMillis = selectedTimestampMs }
        }

        val datePickerDialog = remember(context, selectedTimestampMs) {
            android.app.DatePickerDialog(
                context,
                { _, year, month, dayOfMonth ->
                    val pickedCal = Calendar.getInstance().apply {
                        set(Calendar.YEAR, year)
                        set(Calendar.MONTH, month)
                        set(Calendar.DAY_OF_MONTH, dayOfMonth)
                        set(Calendar.HOUR_OF_DAY, 12)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                    }
                    selectedTimestampMs = pickedCal.timeInMillis
                    useTodayDate = false
                },
                calendar.get(Calendar.YEAR),
                calendar.get(Calendar.MONTH),
                calendar.get(Calendar.DAY_OF_MONTH)
            )
        }

        AlertDialog(
            onDismissRequest = { showAddRecordDialog = false },
            title = { Text("Record Oil Change") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Record a manual oil change to reset the service schedule.", style = MaterialTheme.typography.bodySmall)

                    OutlinedTextField(
                        value = odoText,
                        onValueChange = { odoText = it.filter { c -> c.isDigit() } },
                        label = { Text("Odometer at Oil Change (km)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // --- Date Selection ---
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Oil Change Date", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            FilterChip(
                                selected = useTodayDate,
                                onClick = {
                                    useTodayDate = true
                                    selectedTimestampMs = System.currentTimeMillis()
                                },
                                label = { Text("Today") },
                                leadingIcon = if (useTodayDate) { { Icon(Icons.Default.Check, null, Modifier.size(16.dp)) } } else null,
                                modifier = Modifier.weight(1f)
                            )

                            FilterChip(
                                selected = !useTodayDate,
                                onClick = {
                                    useTodayDate = false
                                    datePickerDialog.show()
                                },
                                label = {
                                    Text(
                                        if (useTodayDate) "Select Date"
                                        else OilCalculator.formatDate(selectedTimestampMs)
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.CalendarToday, null, Modifier.size(16.dp)) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = notesText,
                        onValueChange = { notesText = it },
                        label = { Text("Oil Type / Notes (optional)") },
                        placeholder = { Text("e.g. AHM MPX2 10W-30") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val odoKm = odoText.toIntOrNull() ?: currentOdometer
                        val finalTimestamp = if (useTodayDate) System.currentTimeMillis() else selectedTimestampMs
                        val newRecord = OilChangeRecord(
                            odometerKm = odoKm,
                            timestampMs = finalTimestamp,
                            notes = notesText.trim()
                        )
                        repository.addRecord(newRecord)
                        onUpdateOdometerOnEsp32?.invoke(repository.currentOdometerKm)
                        records = repository.getRecords()
                        showAddRecordDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed)
                ) {
                    Text("Save Record")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddRecordDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

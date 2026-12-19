package com.emmanueldebrah.padelbuddy.feature.social

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.emmanueldebrah.padelbuddy.social.Recurrence
import com.emmanueldebrah.padelbuddy.social.SocialRepository
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

data class ScheduleState(
    val title: String = "Weekly game",
    /** The next 7 days, starting today. */
    val days: List<LocalDate> = emptyList(),
    val dayIndex: Int = 0,
    val hour: Int = 19,
    val minute: Int = 0,
    val durationMinutes: Int = 90,
    val weekly: Boolean = true,
    val saving: Boolean = false,
    val error: String? = null,
    val saved: Boolean = false,
)

class ScheduleSessionViewModel(
    private val repository: SocialRepository,
    private val groupId: String,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val clock: () -> Instant = { Clock.System.now() },
) : ViewModel() {
    private val _state = MutableStateFlow(
        ScheduleState(days = clock().toLocalDateTime(zone).date.let { today -> List(7) { today.plus(it, DateTimeUnit.DAY) } }),
    )
    val state: StateFlow<ScheduleState> = _state.asStateFlow()

    fun setTitle(title: String) = _state.update { it.copy(title = title, error = null) }
    fun setDay(index: Int) = _state.update { it.copy(dayIndex = index, error = null) }
    fun setWeekly(weekly: Boolean) = _state.update { it.copy(weekly = weekly) }

    /** Moves the start time by 15-minute steps, wrapping round midnight. */
    fun shiftTime(steps: Int) = _state.update {
        val total = ((it.hour * 60 + it.minute + steps * 15) % (24 * 60) + 24 * 60) % (24 * 60)
        it.copy(hour = total / 60, minute = total % 60, error = null)
    }

    fun shiftDuration(steps: Int) = _state.update {
        it.copy(durationMinutes = (it.durationMinutes + steps * 15).coerceIn(30, 240))
    }

    fun startsAt(s: ScheduleState = state.value): Instant =
        LocalDateTime(s.days[s.dayIndex], LocalTime(s.hour, s.minute)).toInstant(zone)

    fun save() {
        val s = state.value
        if (s.saving) return
        val start = startsAt(s)
        when {
            s.title.isBlank() -> _state.update { it.copy(error = "Give the session a name.") }
            start <= clock() -> _state.update { it.copy(error = "Pick a time in the future.") }
            else -> {
                _state.update { it.copy(saving = true) }
                viewModelScope.launch {
                    val result = runCatching {
                        repository.scheduleSession(
                            groupId, s.title, start, s.durationMinutes, zone.id,
                            if (s.weekly) Recurrence.WEEKLY else null,
                        )
                    }
                    _state.update { it.copy(saving = false, saved = result.isSuccess, error = result.exceptionOrNull()?.message) }
                }
            }
        }
    }
}

@Composable
fun ScheduleSessionScreen(viewModel: ScheduleSessionViewModel, onDone: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.saved) { if (state.saved) onDone() }
    ScheduleSessionContent(
        state = state,
        onBack = onDone,
        onTitle = viewModel::setTitle,
        onDay = viewModel::setDay,
        onShiftTime = viewModel::shiftTime,
        onShiftDuration = viewModel::shiftDuration,
        onWeekly = viewModel::setWeekly,
        onSave = viewModel::save,
    )
}

@Composable
fun ScheduleSessionContent(
    state: ScheduleState,
    onBack: () -> Unit,
    onTitle: (String) -> Unit,
    onDay: (Int) -> Unit,
    onShiftTime: (Int) -> Unit,
    onShiftDuration: (Int) -> Unit,
    onWeekly: (Boolean) -> Unit,
    onSave: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Schedule a session") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            OutlinedTextField(
                value = state.title,
                onValueChange = onTitle,
                label = { Text("Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("Day", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.days.forEachIndexed { index, date ->
                    FilterChip(
                        selected = index == state.dayIndex,
                        onClick = { onDay(index) },
                        label = { Text(if (index == 0) "Today" else "${dayName(date.dayOfWeek)} ${date.day}") },
                    )
                }
            }
            Stepper(label = "Starts at ${twoDigits(state.hour)}:${twoDigits(state.minute)}", onMinus = { onShiftTime(-1) }, onPlus = { onShiftTime(1) })
            Stepper(label = "Lasts ${state.durationMinutes} minutes", onMinus = { onShiftDuration(-1) }, onPlus = { onShiftDuration(1) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Every week", modifier = Modifier.weight(1f))
                Switch(checked = state.weekly, onCheckedChange = onWeekly)
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = onSave, enabled = !state.saving, modifier = Modifier.fillMaxWidth()) {
                Text(if (state.saving) "Saving…" else "Save session")
            }
        }
    }
}

@Composable
private fun Stepper(label: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onMinus) { Text("−") }
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        OutlinedButton(onClick = onPlus) { Text("+") }
    }
}

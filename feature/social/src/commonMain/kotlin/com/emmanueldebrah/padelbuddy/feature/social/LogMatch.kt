package com.emmanueldebrah.padelbuddy.feature.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.emmanueldebrah.padelbuddy.core.GameFormat
import com.emmanueldebrah.padelbuddy.social.MatchDraft
import com.emmanueldebrah.padelbuddy.social.Member
import com.emmanueldebrah.padelbuddy.social.Score
import com.emmanueldebrah.padelbuddy.social.Session
import com.emmanueldebrah.padelbuddy.social.SocialRepository
import com.emmanueldebrah.padelbuddy.social.nextOccurrence
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LogMatchForm(
    val format: GameFormat = GameFormat.DOUBLES,
    /** One entry per position: a user id, or null for Player X. */
    val team1: List<String?> = emptyList(),
    val team2: List<String?> = emptyList(),
    val scoreText: String = "",
    val linkToSession: Boolean = true,
    val saving: Boolean = false,
    val error: String? = null,
    val saved: Boolean = false,
)

data class LogMatchState(
    val form: LogMatchForm = LogMatchForm(),
    val members: List<Member> = emptyList(),
    /** The session happening around now, if any, e.g. "Tuesday night". */
    val currentSession: Session? = null,
)

class LogMatchViewModel(
    private val repository: SocialRepository,
    private val groupId: String,
    private val me: String,
    private val clock: () -> Instant = { Clock.System.now() },
) : ViewModel() {
    private val form = MutableStateFlow(blankForm(GameFormat.DOUBLES))

    val state: StateFlow<LogMatchState> = combine(
        form,
        repository.members(groupId),
        repository.sessions(groupId),
    ) { f, members, sessions ->
        LogMatchState(form = f, members = members, currentSession = currentSession(sessions))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LogMatchState(form = form.value))

    fun setFormat(format: GameFormat) = form.update {
        if (it.format == format) it else blankForm(format).copy(scoreText = it.scoreText)
    }

    fun setPlayer(team: Int, position: Int, userId: String?) = form.update { f ->
        // Picking someone already placed elsewhere moves them here.
        fun List<String?>.without(id: String?) = map { if (id != null && it == id) null else it }
        val t1 = f.team1.without(userId)
        val t2 = f.team2.without(userId)
        if (team == 1) {
            f.copy(team1 = t1.toMutableList().also { it[position] = userId }, team2 = t2, error = null)
        } else {
            f.copy(team1 = t1, team2 = t2.toMutableList().also { it[position] = userId }, error = null)
        }
    }

    fun setScoreText(text: String) = form.update { it.copy(scoreText = text, error = null) }

    fun setLinkToSession(link: Boolean) = form.update { it.copy(linkToSession = link) }

    fun save() {
        val f = form.value
        if (f.saving) return
        val score = if (f.scoreText.isBlank()) null else Score.parse(f.scoreText)
        if (f.scoreText.isNotBlank() && score == null) {
            form.update { it.copy(error = "Type the score like 6-4 3-6 10-8, or leave it empty.") }
            return
        }
        val draft = runCatching {
            MatchDraft(
                groupId = groupId,
                sessionId = state.value.currentSession?.id?.takeIf { f.linkToSession },
                format = f.format,
                playedAt = clock(),
                team1 = f.team1,
                team2 = f.team2,
                score = score,
            )
        }.getOrElse { e ->
            form.update { it.copy(error = e.message) }
            return
        }
        form.update { it.copy(saving = true) }
        viewModelScope.launch {
            val result = runCatching { repository.logMatch(draft) }
            form.update {
                it.copy(saving = false, saved = result.isSuccess, error = result.exceptionOrNull()?.message)
            }
        }
    }

    private fun blankForm(format: GameFormat): LogMatchForm {
        val perSide = format.playersPerSide
        return LogMatchForm(
            format = format,
            team1 = listOf<String?>(me) + List(perSide - 1) { null },
            team2 = List(perSide) { null },
        )
    }

    /** A session that started in the last 6 hours or starts in the next 2. */
    private fun currentSession(sessions: List<Session>): Session? {
        val now = clock()
        return sessions
            .mapNotNull { s -> s.nextOccurrence(now - 6.hours)?.let { s to it } }
            .filter { (_, start) -> start <= now + 2.hours }
            .minByOrNull { (_, start) -> start }
            ?.first
    }
}

@Composable
fun LogMatchScreen(viewModel: LogMatchViewModel, me: String, onDone: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.form.saved) { if (state.form.saved) onDone() }
    LogMatchContent(
        state = state,
        me = me,
        onBack = onDone,
        onFormat = viewModel::setFormat,
        onPlayer = viewModel::setPlayer,
        onScoreText = viewModel::setScoreText,
        onLinkToSession = viewModel::setLinkToSession,
        onSave = viewModel::save,
    )
}

@Composable
fun LogMatchContent(
    state: LogMatchState,
    me: String,
    onBack: () -> Unit,
    onFormat: (GameFormat) -> Unit,
    onPlayer: (team: Int, position: Int, userId: String?) -> Unit,
    onScoreText: (String) -> Unit,
    onLinkToSession: (Boolean) -> Unit,
    onSave: () -> Unit,
) {
    val form = state.form
    val members = state.members.associateBy { it.userId }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Log match") },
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = form.format == GameFormat.DOUBLES, onClick = { onFormat(GameFormat.DOUBLES) }, label = { Text("Doubles") })
                FilterChip(selected = form.format == GameFormat.SINGLES, onClick = { onFormat(GameFormat.SINGLES) }, label = { Text("Singles") })
            }
            listOf(1 to form.team1, 2 to form.team2).forEach { (team, players) ->
                Text(if (team == 1) "Team 1" else "Team 2", style = MaterialTheme.typography.titleSmall)
                players.forEachIndexed { position, userId ->
                    PlayerPicker(
                        current = playerName(userId, me, members),
                        options = listOf<Pair<String?, String>>(me to "You") +
                            state.members.filter { it.userId != me }.map { it.userId to it.displayName } +
                            (null to PLAYER_X),
                        onPick = { onPlayer(team, position, it) },
                    )
                }
            }
            OutlinedTextField(
                value = form.scoreText,
                onValueChange = onScoreText,
                label = { Text("Score (team 1 first), e.g. 6-4 3-6 10-8") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                modifier = Modifier.fillMaxWidth(),
            )
            state.currentSession?.let { session ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = form.linkToSession, onCheckedChange = onLinkToSession)
                    Text("Part of ${session.title}")
                }
            }
            Text(
                "Players outside the group show as Player X until they claim their place.",
                style = MaterialTheme.typography.bodySmall,
            )
            form.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(onClick = onSave, enabled = !form.saving, modifier = Modifier.fillMaxWidth()) {
                Text(if (form.saving) "Saving…" else "Save match")
            }
        }
    }
}

@Composable
private fun PlayerPicker(current: String, options: List<Pair<String?, String>>, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text(current) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onPick(id) })
            }
        }
    }
}

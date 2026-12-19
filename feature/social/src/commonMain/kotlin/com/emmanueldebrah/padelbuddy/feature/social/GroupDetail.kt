package com.emmanueldebrah.padelbuddy.feature.social

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.emmanueldebrah.padelbuddy.social.Match
import com.emmanueldebrah.padelbuddy.social.Member
import com.emmanueldebrah.padelbuddy.social.Record
import com.emmanueldebrah.padelbuddy.social.Records
import com.emmanueldebrah.padelbuddy.social.Score
import com.emmanueldebrah.padelbuddy.social.ScoreStatus
import com.emmanueldebrah.padelbuddy.social.SocialRepository
import com.emmanueldebrah.padelbuddy.social.Team
import com.emmanueldebrah.padelbuddy.social.nextOccurrence
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone

data class MatchRow(
    val id: String,
    val whenText: String,
    val team1: String,
    val team2: String,
    /** From team one's side, e.g. "6-4 3-6 10-8". */
    val score: String?,
    val status: ScoreStatus,
    /** Whether the user played and won (true), lost (false), or didn't play / no result (null). */
    val iWon: Boolean?,
    /** The single submitted score the user can confirm with one tap. */
    val scoreToConfirm: Score?,
    /** The user played or recorded this match, so may submit a score. */
    val canSubmit: Boolean,
)

data class RecordRow(val name: String, val record: Record)

sealed interface InviteState {
    data object Hidden : InviteState
    data object Loading : InviteState
    data class Shown(val code: String) : InviteState
    data class Failed(val message: String) : InviteState
}

data class GroupState(
    val name: String = "",
    val nextSession: String? = null,
    val members: List<Member> = emptyList(),
    val sharingStats: Boolean = false,
    val matches: List<MatchRow> = emptyList(),
    val overall: Record = Record(),
    val headToHead: List<RecordRow> = emptyList(),
    val partners: List<RecordRow> = emptyList(),
    val pendingUploads: Long = 0,
    val invite: InviteState = InviteState.Hidden,
    val message: String? = null,
)

class GroupViewModel(
    private val repository: SocialRepository,
    private val groupId: String,
    private val me: String,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val clock: () -> Instant = { Clock.System.now() },
) : ViewModel() {
    private val extras = MutableStateFlow(GroupState())

    val state: StateFlow<GroupState> = combine(
        repository.group(groupId),
        repository.members(groupId),
        repository.sessions(groupId),
        repository.matches(groupId),
        repository.pendingUploads,
    ) { group, members, sessions, matches, pending ->
        val byId = members.associateBy { it.userId }
        val now = clock()
        val next = sessions
            .mapNotNull { s -> s.nextOccurrence(now)?.let { s to it } }
            .minByOrNull { it.second }
        GroupState(
            name = group?.name ?: "",
            nextSession = next?.let { (session, at) -> "${session.title}: ${formatWhen(at, zone)}" },
            members = members,
            sharingStats = byId[me]?.shareStats ?: false,
            matches = matches.map { row(it, byId) },
            overall = Records.overall(me, matches),
            headToHead = recordRows(Records.headToHead(me, matches), byId),
            partners = recordRows(Records.partners(me, matches), byId),
            pendingUploads = pending,
        )
    }.combine(extras) { data, extra ->
        data.copy(invite = extra.invite, message = extra.message)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GroupState())

    fun createInvite() {
        extras.update { it.copy(invite = InviteState.Loading) }
        viewModelScope.launch {
            val result = repository.createInvite(groupId)
            extras.update {
                it.copy(
                    invite = result.fold(
                        onSuccess = { code -> InviteState.Shown(code) },
                        onFailure = { e -> InviteState.Failed(e.message ?: "Couldn't create a code.") },
                    ),
                )
            }
        }
    }

    fun dismissInvite() = extras.update { it.copy(invite = InviteState.Hidden) }

    fun submitScore(matchId: String, score: Score) {
        viewModelScope.launch { repository.submitScore(matchId, score) }
    }

    /** Parses a typed score; returns false (and says why) if it isn't valid. */
    fun submitTypedScore(matchId: String, text: String): Boolean {
        val score = Score.parse(text)
        if (score == null) {
            extras.update { it.copy(message = "Type the score like 6-4 3-6 10-8.") }
            return false
        }
        submitScore(matchId, score)
        return true
    }

    fun setSharingStats(share: Boolean) {
        viewModelScope.launch { repository.setShareStats(groupId, share) }
    }

    fun messageShown() = extras.update { it.copy(message = null) }

    private fun row(match: Match, members: Map<String, Member>): MatchRow {
        fun names(team: Team) = match.team(team).joinToString(" & ") { playerName(it.userId, me, members) }
        val myTeam = match.teamOf(me)
        val confirmed = match.confirmedScore
        val iPlayed = myTeam != null
        val canSubmit = iPlayed || match.recordedBy == me
        val submitters = match.scoreEntries.map { it.submittedBy }.toSet()
        return MatchRow(
            id = match.id,
            whenText = formatWhen(match.playedAt, zone),
            team1 = names(Team.ONE),
            team2 = names(Team.TWO),
            score = confirmed?.toString(),
            status = match.scoreStatus,
            iWon = if (myTeam != null) confirmed?.winner?.let { it == myTeam } else null,
            scoreToConfirm = confirmed.takeIf { match.scoreStatus == ScoreStatus.SINGLE && canSubmit && me !in submitters },
            canSubmit = canSubmit,
        )
    }

    private fun recordRows(records: Map<String, Record>, members: Map<String, Member>) =
        records.map { (id, record) -> RecordRow(playerName(id, me, members), record) }
            .sortedWith(compareByDescending<RecordRow> { it.record.played }.thenBy { it.name })
}

@Composable
fun GroupScreen(
    viewModel: GroupViewModel,
    onBack: () -> Unit,
    onLogMatch: () -> Unit,
    onSchedule: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    GroupContent(
        state = state,
        onBack = onBack,
        onLogMatch = onLogMatch,
        onSchedule = onSchedule,
        onInvite = viewModel::createInvite,
        onDismissInvite = viewModel::dismissInvite,
        onConfirmScore = viewModel::submitScore,
        onTypeScore = viewModel::submitTypedScore,
        onSharingChange = viewModel::setSharingStats,
        onDismissMessage = viewModel::messageShown,
    )
}

@Composable
fun GroupContent(
    state: GroupState,
    onBack: () -> Unit,
    onLogMatch: () -> Unit,
    onSchedule: () -> Unit,
    onInvite: () -> Unit,
    onDismissInvite: () -> Unit,
    onConfirmScore: (String, Score) -> Unit,
    onTypeScore: (String, String) -> Boolean,
    onSharingChange: (Boolean) -> Unit,
    onDismissMessage: () -> Unit,
) {
    var scoringMatch by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.name) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = { TextButton(onClick = onInvite) { Text("Invite") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.pendingUploads > 0) item { SyncNote(state.pendingUploads) }
            state.message?.let { message ->
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                        TextButton(onClick = onDismissMessage) { Text("OK") }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Next session", style = MaterialTheme.typography.labelLarge)
                        Text(state.nextSession ?: "Nothing scheduled", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onLogMatch) { Text("Log match") }
                            OutlinedButton(onClick = onSchedule) { Text("Schedule") }
                        }
                    }
                }
            }

            item { SectionTitle("Your record: ${state.overall.wins}W ${state.overall.losses}L") }
            if (state.headToHead.isEmpty()) {
                item { Text("Log a match with a score to start your records.") }
            } else {
                item { Text("Against", style = MaterialTheme.typography.labelLarge) }
                items(state.headToHead, key = { "h2h-" + it.name }) { RecordLine(it) }
                if (state.partners.isNotEmpty()) {
                    item { Text("Partnering", style = MaterialTheme.typography.labelLarge) }
                    items(state.partners, key = { "p-" + it.name }) { RecordLine(it) }
                }
            }

            item { SectionTitle("Matches") }
            if (state.matches.isEmpty()) item { Text("No matches yet.") }
            items(state.matches, key = { it.id }) { match ->
                MatchCard(
                    match = match,
                    onConfirm = { score -> onConfirmScore(match.id, score) },
                    onEnterScore = { scoringMatch = match.id },
                )
            }

            item { SectionTitle("Members") }
            items(state.members, key = { "m-" + it.userId }) { member ->
                Text(member.displayName + if (member.role.name == "ADMIN") " (admin)" else "")
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Share my stats with this group")
                        Text(
                            "Off by default. Scores are always shared; this covers stats from recordings.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(checked = state.sharingStats, onCheckedChange = onSharingChange)
                }
            }
        }
    }

    when (val invite = state.invite) {
        InviteState.Hidden -> Unit
        else -> AlertDialog(
            onDismissRequest = onDismissInvite,
            title = { Text("Invite to ${state.name}") },
            text = {
                when (invite) {
                    InviteState.Loading -> Text("Creating a code…")
                    is InviteState.Shown -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Send this code to the people you play with. It works for 7 days.")
                        SelectionContainer {
                            Text(invite.code, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        }
                    }
                    is InviteState.Failed -> Text(invite.message)
                    InviteState.Hidden -> Unit
                }
            },
            confirmButton = { TextButton(onClick = onDismissInvite) { Text("Done") } },
        )
    }

    scoringMatch?.let { matchId ->
        TextInputDialog(
            title = "Enter the score",
            label = "e.g. 6-4 3-6 10-8",
            confirm = "Submit",
            onConfirm = { text -> if (onTypeScore(matchId, text)) scoringMatch = null },
            onDismiss = { scoringMatch = null },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Column {
        HorizontalDivider()
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun RecordLine(row: RecordRow) {
    Row(Modifier.fillMaxWidth()) {
        Text(row.name, modifier = Modifier.weight(1f))
        Text("${row.record.wins}W ${row.record.losses}L")
    }
}

@Composable
private fun MatchCard(match: MatchRow, onConfirm: (Score) -> Unit, onEnterScore: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(match.whenText, style = MaterialTheme.typography.labelMedium)
            Text("${match.team1}  vs  ${match.team2}", style = MaterialTheme.typography.bodyLarge)
            val status = when (match.status) {
                ScoreStatus.NONE -> "No score yet"
                ScoreStatus.SINGLE -> "${match.score} (waiting for confirmation)"
                ScoreStatus.AGREED -> match.score ?: ""
                ScoreStatus.DISPUTED -> "Scores don't match. Enter the right one."
            }
            Text(status, fontWeight = if (match.status == ScoreStatus.AGREED) FontWeight.Bold else FontWeight.Normal)
            match.iWon?.let { Text(if (it) "You won" else "You lost", style = MaterialTheme.typography.labelMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                match.scoreToConfirm?.let { score ->
                    TextButton(onClick = { onConfirm(score) }) { Text("Confirm $score") }
                }
                if (match.canSubmit && match.status != ScoreStatus.AGREED) {
                    TextButton(onClick = onEnterScore) { Text(if (match.status == ScoreStatus.NONE) "Add score" else "Enter score") }
                }
            }
        }
    }
}

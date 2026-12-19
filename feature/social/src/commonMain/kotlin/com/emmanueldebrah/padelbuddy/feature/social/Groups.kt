package com.emmanueldebrah.padelbuddy.feature.social

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.emmanueldebrah.padelbuddy.social.Group
import com.emmanueldebrah.padelbuddy.social.GroupRole
import com.emmanueldebrah.padelbuddy.social.SocialRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GroupsState(
    val groups: List<Group> = emptyList(),
    val pendingUploads: Long = 0,
    val refreshing: Boolean = false,
    val message: String? = null,
    /** Set after creating or joining, so the screen can open the group. */
    val openGroupId: String? = null,
)

class GroupsViewModel(private val repository: SocialRepository) : ViewModel() {
    private val extras = MutableStateFlow(GroupsState())

    val state: StateFlow<GroupsState> = combine(repository.groups(), repository.pendingUploads, extras) { groups, pending, extra ->
        extra.copy(groups = groups, pendingUploads = pending)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GroupsState())

    init {
        refresh()
    }

    fun refresh() {
        extras.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val result = repository.refresh()
            extras.update { it.copy(refreshing = false, message = result.exceptionOrNull()?.message) }
        }
    }

    fun createGroup(name: String) {
        viewModelScope.launch {
            val id = runCatching { repository.createGroup(name) }
            extras.update { it.copy(openGroupId = id.getOrNull(), message = id.exceptionOrNull()?.message) }
        }
    }

    fun joinGroup(code: String) {
        viewModelScope.launch {
            val id = repository.joinGroup(code)
            extras.update { it.copy(openGroupId = id.getOrNull(), message = id.exceptionOrNull()?.message) }
        }
    }

    fun groupOpened() = extras.update { it.copy(openGroupId = null) }

    fun messageShown() = extras.update { it.copy(message = null) }
}

@Composable
fun GroupsScreen(
    viewModel: GroupsViewModel,
    onOpenGroup: (String) -> Unit,
    onSignOut: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.openGroupId) {
        state.openGroupId?.let {
            viewModel.groupOpened()
            onOpenGroup(it)
        }
    }
    GroupsContent(
        state = state,
        onOpenGroup = onOpenGroup,
        onCreateGroup = viewModel::createGroup,
        onJoinGroup = viewModel::joinGroup,
        onRefresh = viewModel::refresh,
        onDismissMessage = viewModel::messageShown,
        onSignOut = onSignOut,
    )
}

@Composable
fun GroupsContent(
    state: GroupsState,
    onOpenGroup: (String) -> Unit,
    onCreateGroup: (String) -> Unit,
    onJoinGroup: (String) -> Unit,
    onRefresh: () -> Unit,
    onDismissMessage: () -> Unit,
    onSignOut: () -> Unit,
) {
    var creating by remember { mutableStateOf(false) }
    var joining by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Your groups") },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !state.refreshing) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                    TextButton(onClick = onSignOut) { Text("Sign out") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { creating = true },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text("New group") },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.pendingUploads > 0) {
                item { SyncNote(state.pendingUploads) }
            }
            state.message?.let { message ->
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                        TextButton(onClick = onDismissMessage) { Text("OK") }
                    }
                }
            }
            if (state.groups.isEmpty()) {
                item {
                    Text(
                        "No groups yet. Create one for the people you play with, or join with a code a friend sent you.",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            items(state.groups, key = { it.id }) { group ->
                Card(modifier = Modifier.fillMaxWidth().clickable { onOpenGroup(group.id) }) {
                    Column(Modifier.padding(16.dp)) {
                        Text(group.name, style = MaterialTheme.typography.titleMedium)
                        if (group.myRole == GroupRole.ADMIN) {
                            Text("Admin", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            item {
                TextButton(onClick = { joining = true }) { Text("Join a group with a code") }
            }
        }
    }

    if (creating) {
        TextInputDialog(
            title = "New group",
            label = "Group name",
            confirm = "Create",
            onConfirm = { creating = false; onCreateGroup(it) },
            onDismiss = { creating = false },
        )
    }
    if (joining) {
        TextInputDialog(
            title = "Join a group",
            label = "Invite code",
            confirm = "Join",
            onConfirm = { joining = false; onJoinGroup(it) },
            onDismiss = { joining = false },
        )
    }
}

@Composable
internal fun SyncNote(pending: Long) {
    Text(
        if (pending == 1L) "1 change waiting to sync" else "$pending changes waiting to sync",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.secondary,
    )
}

@Composable
internal fun TextInputDialog(
    title: String,
    label: String,
    confirm: String,
    initial: String = "",
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text(label) }, singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

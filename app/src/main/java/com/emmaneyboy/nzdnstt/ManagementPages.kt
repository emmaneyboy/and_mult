package com.emmaneyboy.nzdnstt

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.emmaneyboy.nzdnstt.clones.CloneManager
import com.emmaneyboy.nzdnstt.model.CloneInstance
import com.emmaneyboy.nzdnstt.model.CloneRuntime
import com.emmaneyboy.nzdnstt.model.CloneState
import com.emmaneyboy.nzdnstt.model.PendingHostKey
import com.emmaneyboy.nzdnstt.model.TunnelConfiguration
import com.emmaneyboy.nzdnstt.model.TunnelProfile
import com.emmaneyboy.nzdnstt.vpn.DRAIN_GRACE_MS
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.ACTION_CANCEL_DRAIN
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.ACTION_DRAIN_CLONE
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.ACTION_RESTART
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.ACTION_START
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.ACTION_STOP_CLONE

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ClonesPage(
    config: TunnelConfiguration,
    runtime: Map<String, CloneRuntime>,
    commandsEnabled: Boolean,
    add: (TunnelProfile?) -> Unit,
    command: (String, List<String>) -> Unit,
    delete: (List<CloneInstance>, () -> Unit) -> Unit,
    duplicate: (CloneInstance) -> Unit,
    changeWeight: (CloneInstance) -> Unit,
    verify: (CloneInstance, PendingHostKey) -> Unit
) {
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var selection by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    val profiles = config.profiles.associateBy { it.id }
    val selectedProfile = filter?.let { profiles[it] }
    val visible = if (selectedProfile == null) config.clones else config.clones.filter { it.profileId == selectedProfile.id }
    val selectedIds = selection.orEmpty().toSet()
    val selected = visible.filter { it.id in selectedIds }
    val selecting = selection != null
    val canAdd = config.clones.size < CloneManager.MAX_CLONES

    fun toggle(id: String) {
        selection = ArrayList(if (id in selectedIds) selectedIds - id else selectedIds + id)
    }

    BackHandler(enabled = selecting) { selection = null }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Clones", style = MaterialTheme.typography.titleLarge)
                    Text("${config.clones.size} of ${CloneManager.MAX_CLONES} slots used",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (selecting) TextButton(onClick = { selection = null }) { Text("Done") }
                else Button(enabled = canAdd, onClick = { add(selectedProfile) }) { Text("Add clones") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
                if (config.profiles.size > 1) {
                    ProfileFilter(config.profiles, selectedProfile) {
                        filter = it?.id
                        if (selecting) selection = arrayListOf()
                    }
                }
                if (!selecting && visible.isNotEmpty()) {
                    TextButton(onClick = { selection = arrayListOf() }) { Text("Select clones") }
                }
            }
            if (selecting) {
                val allSelected = visible.isNotEmpty() && selected.size == visible.size
                val start = selected.filter {
                    profiles.getValue(it.profileId).hasSshCredential &&
                        !isStartingOrRunning(runtime[it.id]?.state) && runtime[it.id]?.state != CloneState.NEEDS_TRUST
                }.map { it.id }
                val stop = selected.filter {
                    isStartingOrRunning(runtime[it.id]?.state) || runtime[it.id]?.state == CloneState.NEEDS_TRUST
                }.map { it.id }
                val restart = selected.filter {
                    profiles.getValue(it.profileId).hasSshCredential &&
                        runtime[it.id]?.draining != true &&
                        (runtime[it.id]?.state ?: CloneState.STOPPED) != CloneState.STOPPED
                }.map { it.id }
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${selected.size} selected", modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium)
                            TextButton(enabled = visible.isNotEmpty(), onClick = {
                                selection = if (allSelected) arrayListOf() else ArrayList(visible.map { it.id })
                            }) { Text(if (allSelected) "Clear selection" else "Select all shown") }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(enabled = commandsEnabled && start.isNotEmpty(), onClick = { command(ACTION_START, start) }) { Text("Start") }
                            TextButton(enabled = commandsEnabled && stop.isNotEmpty(), onClick = { command(ACTION_STOP_CLONE, stop) }) { Text("Stop") }
                            TextButton(enabled = commandsEnabled && restart.isNotEmpty(), onClick = { command(ACTION_RESTART, restart) }) { Text("Restart") }
                            TextButton(enabled = selected.isNotEmpty(), onClick = { delete(selected) { selection = null } }) { Text("Delete") }
                        }
                    }
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (visible.isEmpty()) {
                item {
                    Text(when {
                        config.profiles.isEmpty() -> "Create or import a profile before adding clones."
                        selectedProfile != null -> "This profile has no clones."
                        else -> "No clones yet. Use Add clones to create one from a saved profile."
                    }, style = MaterialTheme.typography.bodyMedium)
                }
            }
            items(visible, key = { it.id }) { clone ->
                CloneCard(
                    clone, profiles.getValue(clone.profileId), runtime[clone.id] ?: CloneRuntime(),
                    commandsEnabled, canAdd, selecting, clone.id in selectedIds, { toggle(clone.id) },
                    command = { action -> command(action, listOf(clone.id)) },
                    duplicate = { duplicate(clone) }, changeWeight = { changeWeight(clone) },
                    delete = { delete(listOf(clone)) {} }, verify = { verify(clone, it) }
                )
            }
        }
    }
}

private fun isStartingOrRunning(state: CloneState?) = when (state) {
    CloneState.STARTING, CloneState.RUNNING, CloneState.RECONNECTING -> true
    else -> false
}

@Composable
private fun ProfileFilter(profiles: List<TunnelProfile>, selected: TunnelProfile?, select: (TunnelProfile?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        FilterChip(selected = selected != null, onClick = { expanded = true }, label = {
            Text(selected?.name ?: "All profiles", maxLines = 1, overflow = TextOverflow.Ellipsis)
        })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("All profiles") }, onClick = { expanded = false; select(null) })
            profiles.forEach { profile ->
                DropdownMenuItem(text = { Text(profile.name) }, onClick = { expanded = false; select(profile) })
            }
        }
    }
}

@Composable
private fun CloneCard(
    clone: CloneInstance,
    profile: TunnelProfile,
    runtime: CloneRuntime,
    commandsEnabled: Boolean,
    canDuplicate: Boolean,
    selecting: Boolean,
    selected: Boolean,
    toggleSelection: () -> Unit,
    command: (String) -> Unit,
    duplicate: () -> Unit,
    changeWeight: () -> Unit,
    delete: () -> Unit,
    verify: (PendingHostKey) -> Unit
) {
    val canStart = commandsEnabled && profile.hasSshCredential
    val selection = if (selecting) Modifier.toggleable(selected, role = Role.Checkbox, onValueChange = { toggleSelection() }) else Modifier
    Card(Modifier.fillMaxWidth().then(selection)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.Top) {
            if (selecting) Checkbox(checked = selected, onCheckedChange = null, modifier = Modifier.padding(10.dp))
            Column(Modifier.weight(1f).padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Clone ${clone.ordinal}", style = MaterialTheme.typography.titleMedium)
                CloneStatus(runtime.state, runtime.draining)
                Text("${profile.name} · Weight ${clone.weight}", style = MaterialTheme.typography.bodyMedium)
                val resolver = if (runtime.state == CloneState.RUNNING || runtime.state == CloneState.STARTING) runtime.resolver else null
                Text("UDP ${resolver ?: clone.resolver}", style = MaterialTheme.typography.bodySmall)
                if (resolver != null && resolver != clone.resolver) {
                    Text("Next connection: ${clone.resolver}", style = MaterialTheme.typography.bodySmall)
                }
                if (runtime.state == CloneState.RUNNING) {
                    Text("${runtime.activeConnections} active · ${runtime.latencyMs} ms · ${runtime.failurePermille / 10}% failures",
                        style = MaterialTheme.typography.bodySmall)
                    Text(when {
                        runtime.draining -> "Finishing existing connections for up to ${DRAIN_GRACE_MS / 60_000} minutes."
                        runtime.keepAliveEnabled -> keepAliveSummary(LocalContext.current, runtime.lastKeepAliveMillis)
                        else -> "Keep alive is off for this connection."
                    }, style = MaterialTheme.typography.bodySmall)
                }
                runtime.detail?.let { detail ->
                    if (runtime.state == CloneState.FAILED) FormError(detail)
                    else Text(detail, style = MaterialTheme.typography.bodySmall)
                }
                if (!selecting) {
                    when (runtime.state) {
                        CloneState.STOPPED, CloneState.FAILED -> if (profile.hasSshCredential) {
                            TextButton(enabled = canStart, onClick = { command(ACTION_START) }) { Text("Start") }
                        } else {
                            Text(profile.sshAuth.missingCredential, style = MaterialTheme.typography.bodySmall)
                        }
                        CloneState.NEEDS_TRUST -> runtime.pendingHostKey?.let { key ->
                            TextButton(enabled = commandsEnabled, onClick = { verify(key) }) { Text("Verify key") }
                        }
                        else -> TextButton(enabled = commandsEnabled, onClick = { command(ACTION_STOP_CLONE) }) { Text("Stop") }
                    }
                }
            }
            if (!selecting) {
                ActionsMenu("Clone ${clone.ordinal} actions", buildList {
                    if (runtime.state == CloneState.RUNNING) {
                        add(MenuAction(if (runtime.draining) "Cancel drain" else "Drain and stop", commandsEnabled) {
                            command(if (runtime.draining) ACTION_CANCEL_DRAIN else ACTION_DRAIN_CLONE)
                        })
                    }
                    if (runtime.state != CloneState.STOPPED && !runtime.draining) {
                        add(MenuAction("Restart", canStart) { command(ACTION_RESTART) })
                    }
                    if (runtime.state == CloneState.NEEDS_TRUST) {
                        add(MenuAction("Stop", commandsEnabled) { command(ACTION_STOP_CLONE) })
                    }
                    add(MenuAction("Duplicate", canDuplicate, duplicate))
                    add(MenuAction("Change weight", run = changeWeight))
                    add(MenuAction("Delete clone", run = delete))
                })
            }
        }
    }
}

@Composable
private fun CloneStatus(state: CloneState, draining: Boolean) {
    val colors = MaterialTheme.colorScheme
    val label = when (state) {
        CloneState.STARTING -> "Connecting"
        CloneState.NEEDS_TRUST -> "SSH verification needed"
        CloneState.RUNNING -> if (draining) "Draining" else "Running"
        CloneState.RECONNECTING -> "Reconnecting"
        CloneState.STOPPED -> "Stopped"
        CloneState.FAILED -> "Failed"
    }
    val (container, content) = when (state) {
        CloneState.RUNNING -> if (draining) colors.tertiaryContainer to colors.onTertiaryContainer
            else colors.primaryContainer to colors.onPrimaryContainer
        CloneState.FAILED -> colors.errorContainer to colors.onErrorContainer
        CloneState.NEEDS_TRUST, CloneState.RECONNECTING -> colors.tertiaryContainer to colors.onTertiaryContainer
        else -> colors.surfaceVariant to colors.onSurfaceVariant
    }
    Surface(shape = MaterialTheme.shapes.small, color = container, contentColor = content) {
        Text(label, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfilesPage(
    config: TunnelConfiguration,
    commandsEnabled: Boolean,
    fileActionsEnabled: Boolean,
    create: () -> Unit,
    edit: (TunnelProfile) -> Unit,
    addClones: (TunnelProfile) -> Unit,
    startClones: (List<String>) -> Unit,
    duplicate: (TunnelProfile) -> Unit,
    reorder: (List<String>) -> Unit,
    clearClones: (TunnelProfile) -> Unit,
    reassign: (TunnelProfile) -> Unit,
    forgetKey: (TunnelProfile) -> Unit,
    delete: (List<TunnelProfile>, () -> Unit) -> Unit,
    importFile: () -> Unit,
    exportFile: (String?) -> Unit
) {
    val groups = config.clones.groupBy { it.profileId }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var displayedProfiles by remember(config.profiles) { mutableStateOf(config.profiles) }
    var draggingProfileId by remember { mutableStateOf<String?>(null) }
    var dragOriginalProfiles by remember { mutableStateOf<List<TunnelProfile>?>(null) }
    var dragStartTop by remember { mutableStateOf(0f) }
    var dragDelta by remember { mutableStateOf(0f) }
    var dragItemHeight by remember { mutableStateOf(0f) }
    var autoScrollDirection by remember { mutableStateOf(0f) }
    var autoScrollJob by remember { mutableStateOf<Job?>(null) }
    val edgeThreshold = with(LocalDensity.current) { 48.dp.toPx() }
    var selection by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    val selectedIds = selection.orEmpty().toSet()
    val selected = config.profiles.filter { it.id in selectedIds }
    val selecting = selection != null
    LaunchedEffect(config.profiles, fileActionsEnabled) {
        if (fileActionsEnabled && draggingProfileId == null) displayedProfiles = config.profiles
    }

    fun toggle(id: String) {
        selection = ArrayList(if (id in selectedIds) selectedIds - id else selectedIds + id)
    }

    fun stopAutoScroll() {
        autoScrollDirection = 0f
        autoScrollJob?.cancel()
        autoScrollJob = null
    }

    fun updateDraggedProfile(profileId: String, deltaY: Float) {
        if (draggingProfileId != profileId) return
        dragDelta += deltaY
        val center = dragStartTop + dragDelta + dragItemHeight / 2f
        val profileIds = displayedProfiles.mapTo(mutableSetOf()) { it.id }
        val target = listState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
            val id = item.key as? String
            id != null && id != profileId && id in profileIds &&
                center >= item.offset.toFloat() && center <= (item.offset + item.size).toFloat()
        }
        val targetId = target?.key as? String
        if (targetId != null) {
            val from = displayedProfiles.indexOfFirst { it.id == profileId }
            val to = displayedProfiles.indexOfFirst { it.id == targetId }
            if (from >= 0 && to >= 0 && from != to) {
                displayedProfiles = displayedProfiles.toMutableList().apply {
                    add(to, removeAt(from))
                }
            }
        }

        val layout = listState.layoutInfo
        val direction = when {
            center < layout.viewportStartOffset.toFloat() + edgeThreshold && listState.canScrollBackward -> -1f
            center > layout.viewportEndOffset.toFloat() - edgeThreshold && listState.canScrollForward -> 1f
            else -> 0f
        }
        autoScrollDirection = direction
        if (direction == 0f) {
            autoScrollJob?.cancel()
            autoScrollJob = null
        } else if (autoScrollJob?.isActive != true) {
            autoScrollJob = scope.launch {
                while (autoScrollDirection != 0f && draggingProfileId == profileId) {
                    var scrolled = 0f
                    listState.scroll { scrolled = scrollBy(autoScrollDirection * 6f) }
                    if (scrolled == 0f) {
                        autoScrollDirection = 0f
                        break
                    }
                    dragStartTop -= scrolled
                    delay(16)
                }
                autoScrollJob = null
            }
        }
    }

    BackHandler(enabled = selecting) { selection = null }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Profiles", style = MaterialTheme.typography.titleLarge)
                        Text("Saved connection settings", style = MaterialTheme.typography.bodySmall)
                    }
                    if (selecting) TextButton(onClick = { selection = null }) { Text("Done") }
                    else Button(onClick = create) { Text("New profile") }
                }
                if (!selecting) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(enabled = fileActionsEnabled, onClick = importFile) { Text("Import") }
                        OutlinedButton(enabled = fileActionsEnabled && config.profiles.isNotEmpty(), onClick = { exportFile(null) }) {
                            Text("Export all")
                        }
                        if (config.profiles.isNotEmpty()) {
                            TextButton(onClick = { selection = arrayListOf() }) { Text("Select profiles") }
                        }
                    }
                } else {
                    val allSelected = config.profiles.isNotEmpty() && selected.size == config.profiles.size
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("${selected.size} selected", modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleMedium)
                                TextButton(onClick = {
                                    selection = if (allSelected) arrayListOf() else ArrayList(config.profiles.map { it.id })
                                }) { Text(if (allSelected) "Clear selection" else "Select all") }
                            }
                            TextButton(enabled = fileActionsEnabled && selected.isNotEmpty(), onClick = {
                                delete(selected) { selection = null }
                            }) { Text("Delete selected") }
                        }
                    }
                }
                Text("Profile files contain connection settings. SSH credentials stay on this device.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!selecting && config.profiles.size > 1) {
                    Text("Long-press and drag a profile's handle to reorder it.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (displayedProfiles.isEmpty()) item { Text("Create or import a profile to add clones.") }
        items(displayedProfiles, key = { it.id }) { profile ->
            val clones = groups[profile.id].orEmpty()
            val isSelected = profile.id in selectedIds
            val selectionModifier = if (selecting) {
                Modifier.toggleable(isSelected, role = Role.Checkbox, onValueChange = { toggle(profile.id) })
            } else Modifier
            Card(Modifier.fillMaxWidth().then(selectionModifier)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (selecting) Checkbox(checked = isSelected, onCheckedChange = null, modifier = Modifier.padding(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(profile.name, style = MaterialTheme.typography.titleMedium)
                            Text(profile.host, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (!selecting) {
                            ActionsMenu("Profile actions", buildList {
                                add(MenuAction("Start profile clones", commandsEnabled && clones.isNotEmpty() && profile.hasSshCredential) {
                                    startClones(clones.map { it.id })
                                })
                                add(MenuAction("Duplicate profile", fileActionsEnabled) { duplicate(profile) })
                                add(MenuAction("Clear all clones", clones.isNotEmpty()) { clearClones(profile) })
                                add(MenuAction("Reassign resolvers", profile.dnsttResolvers.size > 1 && clones.isNotEmpty()) { reassign(profile) })
                                add(MenuAction("Export profile", fileActionsEnabled) { exportFile(profile.id) })
                                if (profile.sshFingerprint.isNotEmpty()) add(MenuAction("Forget SSH key") { forgetKey(profile) })
                                add(MenuAction("Delete profile", fileActionsEnabled) { delete(listOf(profile)) {} })
                            })
                            if (fileActionsEnabled && displayedProfiles.size > 1) {
                                val dragModifier = Modifier.pointerInput(profile.id) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == profile.id }
                                            dragOriginalProfiles = displayedProfiles
                                            draggingProfileId = profile.id
                                            dragStartTop = item?.offset?.toFloat() ?: 0f
                                            dragItemHeight = item?.size?.toFloat() ?: 0f
                                            dragDelta = 0f
                                        },
                                        onDragEnd = {
                                            val order = displayedProfiles.map { it.id }
                                            val originalOrder = dragOriginalProfiles.orEmpty().map { it.id }
                                            draggingProfileId = null
                                            dragOriginalProfiles = null
                                            stopAutoScroll()
                                            if (order != originalOrder) reorder(order)
                                        },
                                        onDragCancel = {
                                            dragOriginalProfiles?.let { displayedProfiles = it }
                                            draggingProfileId = null
                                            dragOriginalProfiles = null
                                            stopAutoScroll()
                                        },
                                        onDrag = { change, amount ->
                                            change.consume()
                                            updateDraggedProfile(profile.id, amount.y)
                                        }
                                    )
                                }
                                ProfileDragHandle(profile.name, dragModifier)
                            }
                        }
                    }
                    val resolverSummary = if (profile.dnsttResolvers.size == 1) "UDP ${profile.dnsttResolvers.first()}" else
                        "${profile.dnsttResolvers.size} UDP resolvers · ${profile.resolverAssignment.label}"
                    val cloneSummary = if (clones.size == 1) "1 clone" else "${clones.size} clones"
                    Text("$resolverSummary · $cloneSummary", style = MaterialTheme.typography.bodySmall)
                    if (!profile.hasSshCredential) FormError(profile.sshAuth.missingCredential)
                    if (!selecting) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { edit(profile) }) { Text("Edit") }
                            TextButton(enabled = config.clones.size < CloneManager.MAX_CLONES, onClick = { addClones(profile) }) {
                                Text("Add clones")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileDragHandle(profileName: String, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val radius = with(LocalDensity.current) { 1.5.dp.toPx() }
    val spacing = with(LocalDensity.current) { 6.dp.toPx() }
    Box(
        modifier = modifier.size(48.dp).semantics { contentDescription = "Drag to reorder $profileName" },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(24.dp)) {
            for (row in -1..1) {
                for (column in -1..1) {
                    if (column != 0) {
                        drawCircle(color, radius, Offset(size.width / 2 + column * spacing, size.height / 2 + row * spacing))
                    }
                }
            }
        }
    }
}

private data class MenuAction(val label: String, val enabled: Boolean = true, val run: () -> Unit)

@Composable
private fun ActionsMenu(description: String, actions: List<MenuAction>) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Filled.MoreVert, contentDescription = description) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            actions.forEach { action ->
                DropdownMenuItem(text = { Text(action.label) }, enabled = action.enabled, onClick = {
                    expanded = false
                    action.run()
                })
            }
        }
    }
}

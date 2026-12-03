package com.opervia.example.serviceCompliance.features.operations.presentation.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.AssignmentTurnedIn
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opervia.example.serviceCompliance.R
import com.opervia.example.serviceCompliance.features.operations.presentation.components.FieldCard
import com.opervia.example.serviceCompliance.features.operations.presentation.components.FieldIcon
import com.opervia.example.serviceCompliance.features.operations.presentation.components.IconTile
import com.opervia.example.serviceCompliance.features.operations.presentation.components.PrimaryAction
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldTasksState
import com.opervia.example.serviceCompliance.features.operations.presentation.components.FieldSymbol
import com.opervia.example.serviceCompliance.features.operations.presentation.components.InfoNote
import com.opervia.example.serviceCompliance.features.operations.presentation.components.StatusPill
import com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedObligation
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionRecord
import com.opervia.example.serviceCompliance.features.operations.domain.model.ExecutionResult
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldBlue
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldMuted
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldPaleBlue
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldTeal
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldTheme
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FieldTasksViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class TaskFilter { TODAY, PENDING, OVERDUE, COMPLETED }
private enum class AppSection { HOME, WORK, HISTORY, PROFILE, SYNC }

@Composable
internal fun FieldTasksScreen(
    model: FieldTasksViewModel,
    fullName: String,
    executionHistory: List<ExecutionRecord>,
    localHistoryWarning: String?,
    onOpenObligation: (Long) -> Unit,
    onLogout: () -> Unit,
    onSynchronize: (List<ExecutionRecord>) -> Unit,
    historyContent: @Composable () -> Unit,
    unreadCount: Long = 0,
    followUpContent: (@Composable (onClose: () -> Unit, onOpenSynchronization: () -> Unit) -> Unit)? = null
) {
    val state by model.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.refresh() }
    FieldTasksContent(
        state, fullName, executionHistory, localHistoryWarning, onOpenObligation, onLogout,
        onSynchronize, model::refresh, historyContent, unreadCount, followUpContent
    )
}

@Composable
internal fun FieldTasksContent(
    state: FieldTasksState,
    fullName: String,
    executionHistory: List<ExecutionRecord>,
    localHistoryWarning: String?,
    onOpenObligation: (Long) -> Unit,
    onLogout: () -> Unit,
    onSynchronize: (List<ExecutionRecord>) -> Unit,
    onRefresh: () -> Unit,
    historyContent: @Composable () -> Unit,
    unreadCount: Long = 0,
    followUpContent: (@Composable (onClose: () -> Unit, onOpenSynchronization: () -> Unit) -> Unit)? = null,
    now: Instant = Instant.now()
) {
    var filter by rememberSaveable { mutableStateOf(TaskFilter.TODAY) }
    var section by rememberSaveable { mutableStateOf(AppSection.HOME) }
    var followUpOpen by rememberSaveable { mutableStateOf(false) }
    val locallyCompletedIds = executionHistory.filter { it.result == ExecutionResult.COMPLETED }.map { it.obligationId }.toSet()
    val obligations = state.obligations.map {
        when {
            it.id in locallyCompletedIds -> it.copy(status = "SUBMITTED")
            isOverdueForDisplay(it, now) -> it.copy(status = "OVERDUE")
            else -> it
        }
    }
    val completed = obligations.filter { it.status in completedStatuses || it.id in locallyCompletedIds }
    val unfinished = obligations.filter { it.status !in completedStatuses && it.id !in locallyCompletedIds }
    val overdue = unfinished.filter { it.status == "OVERDUE" }
    val pending = unfinished.filter { it.status != "OVERDUE" }
    val activeFilter = if (section == AppSection.HOME) TaskFilter.TODAY else filter
    val shown = when (activeFilter) {
        TaskFilter.TODAY -> obligations.filter {
            it.id !in locallyCompletedIds && it.status != "OVERDUE" &&
                (it.status == "IN_PROGRESS" || isDueToday(it.dueAt, now))
        }
        TaskFilter.PENDING -> pending
        TaskFilter.OVERDUE -> overdue
        TaskFilter.COMPLETED -> completed
    }

    FieldTheme {
        if (followUpOpen && followUpContent != null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                followUpContent(
                    { followUpOpen = false },
                    {
                        followUpOpen = false
                        section = AppSection.SYNC
                    }
                )
            }
        } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Scaffold(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxSize(),
                containerColor = Color.Transparent,
                bottomBar = {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        val itemColors = NavigationBarItemDefaults.colors(
                            selectedIconColor = FieldBlue, selectedTextColor = FieldBlue,
                            indicatorColor = Color.Transparent,
                            unselectedIconColor = FieldMuted, unselectedTextColor = FieldMuted
                        )
                        NavigationBarItem(selected = section == AppSection.HOME, onClick = { section = AppSection.HOME },
                            icon = { TaskNavigationIcon(if (section == AppSection.HOME) Icons.Filled.Home else Icons.Outlined.Home) },
                            label = { TaskNavigationLabel("Inicio") }, colors = itemColors)
                        NavigationBarItem(selected = section == AppSection.WORK, onClick = {
                            section = AppSection.WORK
                            filter = TaskFilter.TODAY
                        },
                            icon = { TaskNavigationIcon(Icons.Outlined.AssignmentTurnedIn) },
                            label = { TaskNavigationLabel("Trabajo") }, colors = itemColors)
                        NavigationBarItem(selected = section == AppSection.HISTORY, onClick = { section = AppSection.HISTORY },
                            icon = { TaskNavigationIcon(Icons.Outlined.Schedule) },
                            label = { TaskNavigationLabel("Historial") }, colors = itemColors)
                        NavigationBarItem(selected = section == AppSection.PROFILE, onClick = { section = AppSection.PROFILE },
                            icon = { TaskNavigationIcon(Icons.Outlined.Person) },
                            label = { TaskNavigationLabel("Perfil") }, colors = itemColors)
                    }
                }
            ) { padding ->
                Column(
                    Modifier.fillMaxSize()
                        .padding(padding)
                        .consumeWindowInsets(padding)
                        .imePadding()
                        .padding(horizontal = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (section in setOf(AppSection.HOME, AppSection.WORK, AppSection.PROFILE)) Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(LocalDate.now(ZoneId.of("America/Lima")).format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.forLanguageTag("es-PE"))).uppercase(),
                                style = MaterialTheme.typography.labelSmall, color = FieldMuted)
                            Text(when (section) {
                                AppSection.HOME -> "Buenos días, ${fullName.substringBefore(' ').ifBlank { "Operario" }}"
                                AppSection.WORK -> "Trabajo"
                                AppSection.PROFILE -> "Perfil"
                                else -> ""
                            }, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        }
                        if (followUpContent != null) {
                            IconButton(onClick = { followUpOpen = true }) {
                                BadgedBox(
                                    badge = {
                                        if (unreadCount > 0) {
                                            Badge {
                                                Text(if (unreadCount > 99) "99+" else unreadCount.toString())
                                            }
                                        }
                                    }
                                ) {
                                    Icon(
                                        Icons.Outlined.Notifications,
                                        contentDescription = "Avisos",
                                        tint = FieldBlue,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }
                        }
                        IconButton(onClick = { section = AppSection.SYNC }) {
                            Icon(Icons.Filled.CloudSync, contentDescription = "Centro de sincronización", tint = FieldBlue, modifier = Modifier.size(28.dp))
                        }
                        IconButton(onClick = onRefresh, enabled = !state.loading) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Actualizar obligaciones", tint = FieldBlue, modifier = Modifier.size(28.dp))
                        }
                    }
                    localHistoryWarning?.let { InfoNote(it, warning = true) }
                    if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.cacheError?.let { InfoNote(it, warning = true) }
                    if (state.error != null && !state.showingStaleData) {
                        InfoNote(state.error.orEmpty(), warning = true)
                        if (!state.sessionExpired) Button(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Filled.Refresh, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Reintentar")
                        }
                    }
                    if (section == AppSection.HISTORY) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            historyContent()
                        }
                    } else if (section == AppSection.SYNC) {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SyncCenterScreen(state, executionHistory, state.obligations) { onSynchronize(executionHistory) }
                        }
                    } else if (section == AppSection.PROFILE) {
                        FieldCard {
                            Text("Perfil del operario", style = MaterialTheme.typography.titleLarge)
                            Text(fullName, style = MaterialTheme.typography.titleMedium)
                            Text("Sesión autenticada", style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                            Button(onClick = onLogout, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Cerrar sesión")
                            }
                        }
                    } else {
                        if (section == AppSection.WORK) {
                            Text("${state.obligations.size} actividades asignadas", style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val chipColors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = FieldBlue, selectedLabelColor = Color.White,
                                    containerColor = Color.White, labelColor = FieldMuted
                                )
                                FilterChip(filter == TaskFilter.TODAY, { filter = TaskFilter.TODAY }, label = { Text("Hoy") }, shape = CircleShape, colors = chipColors)
                                FilterChip(filter == TaskFilter.PENDING, { filter = TaskFilter.PENDING }, label = { Text("Pendientes ${pending.size}") }, shape = CircleShape, colors = chipColors)
                                FilterChip(filter == TaskFilter.OVERDUE, { filter = TaskFilter.OVERDUE }, label = { Text("Vencidas ${overdue.size}") }, shape = CircleShape, colors = chipColors)
                                FilterChip(filter == TaskFilter.COMPLETED, { filter = TaskFilter.COMPLETED }, label = { Text("Completadas ${completed.size}") }, shape = CircleShape, colors = chipColors)
                            }
                        }
                    }
                    if (section in setOf(AppSection.HOME, AppSection.WORK)) Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (state.showingStaleData) {
                            SavedTasksNotice(onRetry = if (state.sessionExpired) null else onRefresh)
                        }
                        if (!state.loading && state.loaded && shown.isEmpty() &&
                            (activeFilter != TaskFilter.COMPLETED || completed.isEmpty()) && state.error == null) {
                            FieldCard {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = FieldTeal, modifier = Modifier.size(28.dp))
                                    Column {
                                        Text(when (activeFilter) {
                                            TaskFilter.TODAY -> "No hay actividades para hoy"
                                            TaskFilter.OVERDUE -> "No hay actividades vencidas"
                                            TaskFilter.COMPLETED -> "Aún no hay actividades completadas"
                                            else -> "No hay actividades pendientes"
                                        }, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            if (activeFilter == TaskFilter.OVERDUE)
                                                "Aquí se muestran las actividades que superaron su fecha límite."
                                            else "Las obligaciones que te asignen aparecerán aquí.",
                                            style = MaterialTheme.typography.bodySmall, color = FieldMuted
                                        )
                                    }
                                }
                            }
                        }
                        val ordered = shown.sortedWith(compareBy<AssignedObligation> { it.status != "IN_PROGRESS" }
                            .thenBy { it.dueAt })
                        val featured = ordered.firstOrNull {
                            it.status == "IN_PROGRESS" || (section == AppSection.HOME && it.status == "ASSIGNED")
                        }
                        featured?.let { obligation ->
                            ObligationCard(obligation, onClick = { onOpenObligation(obligation.id) })
                        }
                        val remaining = ordered.filter { it.id != featured?.id }
                        val completedIds = completed.map { it.id }.toSet()
                        val remainingPending = remaining.filter { it.id !in completedIds }
                        val remainingCompleted = remaining.filter { it.id in completedIds }
                        if (remainingPending.isNotEmpty()) {
                            Text(when {
                                activeFilter == TaskFilter.OVERDUE -> "Vencidas"
                                section == AppSection.HOME && featured != null -> "Después"
                                else -> "Pendientes"
                            },
                                style = MaterialTheme.typography.titleLarge)
                            ActivityList(remainingPending, onOpenObligation)
                        }
                        if (remainingCompleted.isNotEmpty()) {
                            Text("Completadas", style = MaterialTheme.typography.titleLarge)
                            ActivityList(remainingCompleted, onOpenObligation)
                        }
                        if (!state.loaded && state.loading) {
                            Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun TaskNavigationIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(32.dp))
}

@Composable
private fun TaskNavigationLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp))
}

@Composable
private fun SavedTasksNotice(onRetry: (() -> Unit)?) {
    Surface(
        color = Color(0xFFE3EEFF),
        shape = MaterialTheme.shapes.medium,
        shadowElevation = 2.dp
    ) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(color = Color(0xFFD3E4FC), shape = CircleShape) {
                Icon(
                    Icons.Outlined.CloudOff, contentDescription = null, tint = FieldBlue,
                    modifier = Modifier.padding(8.dp).size(20.dp)
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Lista guardada", style = MaterialTheme.typography.titleMedium)
                StatusPill("Vista local")
                Text(
                    "Mostrando la última lista guardada en este dispositivo.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = FieldMuted
                )
            }
            onRetry?.let {
                TextButton(onClick = it, modifier = Modifier.align(Alignment.CenterVertically)) {
                    Text("Reintentar")
                }
            }
        }
    }
}

@Composable
private fun ObligationCard(obligation: AssignedObligation, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActivityTrack(Modifier.fillMaxHeight().width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(
                        statusLabel(obligation.status),
                        positive = obligation.status in completedStatuses,
                        warning = obligation.status == "OVERDUE"
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Image(
                            painterResource(R.drawable.field_ic_cleaning),
                            contentDescription = null,
                            modifier = Modifier.size(48.dp)
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(obligation.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                FieldIcon(FieldSymbol.Building, Modifier.size(16.dp), tint = FieldMuted)
                                Text(obligation.siteName, style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                            }
                        }
                    }
                    if (obligation.dueAt.isNotBlank()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FieldIcon(FieldSymbol.Clock, Modifier.size(20.dp))
                            Text(
                                "Fecha límite · ${dateLabel(obligation.dueAt)}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = FieldMuted
                            )
                        }
                    }
                }
            }
            PrimaryAction(
                text = if (obligation.status == "IN_PROGRESS") "Continuar" else "Ver detalle",
                onClick = onClick,
                icon = Icons.Filled.PlayArrow
            )
        }
    }
}

@Composable
private fun ActivityTrack(modifier: Modifier) {
    Canvas(modifier) {
        val start = Offset(size.width / 2f, 9.dp.toPx())
        val end = Offset(start.x, size.height - 5.dp.toPx())
        drawLine(FieldTeal.copy(alpha = .45f), start, end, strokeWidth = 1.dp.toPx())
        drawCircle(FieldTeal.copy(alpha = .18f), radius = 6.dp.toPx(), center = start)
        drawCircle(FieldTeal, radius = 3.dp.toPx(), center = start)
        drawCircle(FieldTeal, radius = 2.dp.toPx(), center = end)
    }
}

@Composable
private fun ActivityList(obligations: List<AssignedObligation>, onOpen: (Long) -> Unit) {
    FieldCard {
        obligations.forEachIndexed { index, obligation ->
            if (index > 0) androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(obligation.id) }.padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconTile(FieldSymbol.Clock)
                Column(Modifier.weight(1f)) {
                    Text(obligation.title, style = MaterialTheme.typography.titleSmall)
                    if (obligation.status == "OVERDUE") {
                        StatusPill("Vencida", warning = true)
                    }
                    Text(obligation.siteName, style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                    if (obligation.dueAt.isNotBlank()) {
                        Text(dateLabel(obligation.dueAt), style = MaterialTheme.typography.bodySmall, color = FieldMuted)
                    }
                }
                Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = FieldMuted)
            }
        }
    }
}

private val completedStatuses = setOf("SUBMITTED", "COMPLETED")

internal fun isOverdueForDisplay(obligation: AssignedObligation, now: Instant): Boolean {
    if (obligation.status in completedStatuses) return false
    if (obligation.status == "OVERDUE") return true
    val deadline = runCatching { Instant.parse(obligation.dueAt) }.getOrNull() ?: return false
    return !now.isBefore(deadline)
}

private fun isDueToday(value: String, now: Instant): Boolean {
    if (value.isBlank()) return false
    val lima = ZoneId.of("America/Lima")
    val dueDate = runCatching { Instant.parse(value).atZone(lima).toLocalDate() }
        .recoverCatching { OffsetDateTime.parse(value).atZoneSameInstant(lima).toLocalDate() }
        .getOrNull()
    return dueDate == now.atZone(lima).toLocalDate()
}

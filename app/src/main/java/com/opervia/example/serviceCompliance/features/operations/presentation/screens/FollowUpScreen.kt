package com.opervia.example.serviceCompliance.features.operations.presentation.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveAction
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionStatus
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationResourceTypes
import com.opervia.example.serviceCompliance.features.operations.domain.model.OperatorNotification
import com.opervia.example.serviceCompliance.features.operations.presentation.components.FieldCard
import com.opervia.example.serviceCompliance.features.operations.presentation.components.IconTile
import com.opervia.example.serviceCompliance.features.operations.presentation.components.InfoNote
import com.opervia.example.serviceCompliance.features.operations.presentation.components.StatusPill
import com.opervia.example.serviceCompliance.features.operations.presentation.components.FieldSymbol
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldBlue
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldMuted
import com.opervia.example.serviceCompliance.features.operations.presentation.theme.FieldTheme
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FollowUpSection
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.FollowUpState
import com.opervia.example.serviceCompliance.features.operations.presentation.viewmodel.NotificationFilter

/**
 * Bandeja del operario (BE-US-23) y acceso a sus acciones correctivas (BE-US-21).
 * Se mantiene como una capa sobre las pestañas existentes para no alterar el trabajo de campo.
 */
@Composable
internal fun FollowUpScreen(
    state: FollowUpState,
    onBack: () -> Unit,
    onSection: (FollowUpSection) -> Unit,
    onFilter: (NotificationFilter) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onMarkRead: (OperatorNotification) -> Unit,
    onOpenNotification: (OperatorNotification) -> Unit,
    onOpenCorrective: (Long) -> Unit,
    onRefreshCorrective: () -> Unit,
    onSessionExpired: () -> Unit,
    onLoadMoreCorrective: () -> Unit = {}
) {
    FieldTheme {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Scaffold(
                modifier = Modifier.widthIn(max = 600.dp).fillMaxSize(),
                containerColor = Color.Transparent,
                topBar = {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Avisos", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Text(
                                if (state.unreadCount > 0) "${state.unreadCount} sin leer" else "Todo al día",
                                style = MaterialTheme.typography.bodySmall,
                                color = FieldMuted
                            )
                        }
                        IconButton(
                            onClick = if (state.section == FollowUpSection.INBOX) onRefresh else onRefreshCorrective,
                            enabled = !state.notificationLoading && !state.correctiveLoading
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Actualizar avisos", tint = FieldBlue)
                        }
                    }
                }
            ) { padding ->
                Column(
                    Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val chipColors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = FieldBlue,
                            selectedLabelColor = Color.White,
                            containerColor = Color.White,
                            labelColor = FieldMuted
                        )
                        FilterChip(
                            selected = state.section == FollowUpSection.INBOX,
                            onClick = { onSection(FollowUpSection.INBOX) },
                            label = { Text("Bandeja") },
                            shape = CircleShape,
                            colors = chipColors
                        )
                        FilterChip(
                            selected = state.section == FollowUpSection.CORRECTIVE_ACTIONS,
                            onClick = { onSection(FollowUpSection.CORRECTIVE_ACTIONS) },
                            label = { Text("Acciones correctivas") },
                            shape = CircleShape,
                            colors = chipColors
                        )
                    }
                    when (state.section) {
                        FollowUpSection.INBOX -> InboxContent(
                            state, Modifier.weight(1f), onFilter, onRefresh, onLoadMore, onMarkRead,
                            onOpenNotification, onSessionExpired
                        )
                        FollowUpSection.CORRECTIVE_ACTIONS -> CorrectiveListContent(
                            state, Modifier.weight(1f), onOpenCorrective, onRefreshCorrective,
                            onSessionExpired, onLoadMoreCorrective
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InboxContent(
    state: FollowUpState,
    modifier: Modifier,
    onFilter: (NotificationFilter) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onMarkRead: (OperatorNotification) -> Unit,
    onOpenNotification: (OperatorNotification) -> Unit,
    onSessionExpired: () -> Unit
) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = FieldBlue,
            selectedLabelColor = Color.White,
            containerColor = Color.White,
            labelColor = FieldMuted
        )
        NotificationFilter.entries.forEach { filter ->
            FilterChip(
                selected = state.filter == filter,
                onClick = { onFilter(filter) },
                label = {
                    Text(
                        when (filter) {
                            NotificationFilter.ALL -> "Todos"
                            NotificationFilter.UNREAD -> "Sin leer ${state.unreadCount}"
                            NotificationFilter.CORRECTIVE -> "Correctivas"
                        }
                    )
                },
                shape = CircleShape,
                colors = colors
            )
        }
    }
    if (state.notificationLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
    state.notificationError?.let { message ->
        InfoNote(message, warning = true)
        if (state.sessionExpired) {
            Button(onClick = onSessionExpired, modifier = Modifier.fillMaxWidth()) {
                Text("Iniciar sesión nuevamente")
            }
        } else {
            TextButton(onClick = onRefresh) { Text("Reintentar consulta") }
        }
    }
    if (state.notificationLoaded && state.notifications.isEmpty() && !state.notificationLoading) {
        FieldCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconTile(FieldSymbol.Check)
                Column(Modifier.weight(1f)) {
                    Text("No hay avisos en este filtro", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Las asignaciones y devoluciones aparecerán aquí.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FieldMuted
                    )
                }
            }
        }
    } else {
        LazyColumn(
            modifier,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(state.notifications, key = { it.id }) { notification ->
                NotificationItem(
                    notification = notification,
                    onOpen = { onOpenNotification(notification) },
                    onMarkRead = { onMarkRead(notification) }
                )
            }
            if (state.notificationHasMore) {
                item {
                    Button(
                        onClick = onLoadMore,
                        enabled = !state.notificationLoadingMore,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    ) {
                        if (state.notificationLoadingMore) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text("Cargar más avisos")
                    }
                }
            }
            if (state.notificationAsOf != null) {
                item {
                    Text(
                        "Corte de la bandeja: ${notificationMoment(state.notificationAsOf.orEmpty())}",
                        style = MaterialTheme.typography.labelSmall,
                        color = FieldMuted,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun NotificationItem(
    notification: OperatorNotification,
    onOpen: () -> Unit,
    onMarkRead: () -> Unit
) {
    FieldCard(modifier = Modifier.clickable(onClick = onOpen)) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier.padding(top = 6.dp).size(9.dp)
                    .background(if (notification.read) Color.Transparent else FieldBlue, CircleShape)
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(notification.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusPill(notificationTypeLabel(notification.type), positive = notification.opensCorrectiveAction)
                    Text(
                        notificationMoment(notification.occurredAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = FieldMuted
                    )
                }
                val action = when (notification.resource?.type) {
                    NotificationResourceTypes.OBLIGATION -> "Abrir actividad"
                    NotificationResourceTypes.CORRECTIVE_ACTION -> "Abrir acción correctiva"
                    else -> if (notification.opensSynchronization) "Revisar sincronización" else null
                }
                action?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = FieldBlue, fontWeight = FontWeight.Medium)
                }
            }
            Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = FieldMuted)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (notification.read) "Leída" + (notification.readAt?.let { " · ${notificationMoment(it)}" } ?: "")
                else "Pendiente de lectura",
                style = MaterialTheme.typography.bodySmall,
                color = FieldMuted,
                modifier = Modifier.weight(1f)
            )
            if (!notification.read) {
                TextButton(onClick = onMarkRead) { Text("Marcar leída") }
            }
        }
    }
}

@Composable
private fun CorrectiveListContent(
    state: FollowUpState,
    modifier: Modifier,
    onOpenCorrective: (Long) -> Unit,
    onRefresh: () -> Unit,
    onSessionExpired: () -> Unit,
    onLoadMore: () -> Unit
) {
    if (state.correctiveLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
    state.correctiveError?.let { message ->
        InfoNote(message, warning = true)
        if (state.sessionExpired) {
            Button(onClick = onSessionExpired, modifier = Modifier.fillMaxWidth()) {
                Text("Iniciar sesión nuevamente")
            }
        } else {
            TextButton(onClick = onRefresh) { Text("Reintentar consulta") }
        }
    }
    if (state.correctiveLoaded && state.correctiveActions.isEmpty() && !state.correctiveLoading) {
        FieldCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconTile(FieldSymbol.Check)
                Column(Modifier.weight(1f)) {
                    Text("No tienes acciones correctivas", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Cuando un supervisor te asigne una, aparecerá aquí y en la bandeja.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FieldMuted
                    )
                }
            }
        }
    } else {
        LazyColumn(
            modifier,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(state.correctiveActions, key = { it.id }) { action ->
                CorrectiveCard(action, onOpen = { onOpenCorrective(action.id) })
            }
            if (state.correctiveHasMore) {
                item {
                    TextButton(onClick = onLoadMore,
                        enabled = !state.correctiveLoadingMore && !state.sessionExpired,
                        modifier = Modifier.fillMaxWidth()) {
                        Text(if (state.correctiveLoadingMore) "Cargando…" else "Cargar más correctivas")
                    }
                }
            }
        }
    }
}

@Composable
private fun CorrectiveCard(action: CorrectiveAction, onOpen: () -> Unit) {
    FieldCard(modifier = Modifier.clickable(onClick = onOpen)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusPill(
                correctiveStatusLabel(action.status),
                positive = action.status == CorrectiveActionStatus.CLOSED,
                warning = action.status == CorrectiveActionStatus.OVERDUE ||
                    action.state == CorrectiveActionState.RETURNED
            )
            Spacer(Modifier.weight(1f))
            Text("v${action.version}", style = MaterialTheme.typography.labelSmall, color = FieldMuted)
        }
        Text(action.description, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconTile(FieldSymbol.Clock)
            Text(
                "Fecha límite · ${targetDateLabel(action.targetDate)}",
                style = MaterialTheme.typography.bodySmall,
                color = FieldMuted
            )
        }
        if (action.state == CorrectiveActionState.RETURNED) {
            InfoNote("El supervisor devolvió esta acción. Revisa el motivo y vuelve a enviar tu atención.")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Ver detalle", style = MaterialTheme.typography.labelLarge, color = FieldBlue)
            Spacer(Modifier.weight(1f))
            Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = FieldMuted)
        }
    }
}

private fun notificationMoment(value: String): String =
    if (value.isBlank()) "" else runCatching { dateLabel(value) }.getOrDefault(value)

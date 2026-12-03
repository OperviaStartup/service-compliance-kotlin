package com.opervia.example.serviceCompliance.features.operations.presentation.screens

import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionState
import com.opervia.example.serviceCompliance.features.operations.domain.model.CorrectiveActionStatus
import com.opervia.example.serviceCompliance.features.operations.domain.model.NotificationTypes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

internal fun statusLabel(status: String): String {
    return when (status) {
        "ASSIGNED" -> "Asignada"
        "IN_PROGRESS" -> "En curso"
        "SUBMITTED", "COMPLETED" -> "Completada"
        "OVERDUE" -> "Vencida"
        else -> "No disponible"
    }
}

internal fun dateLabel(value: String): String {
    try {
        val locale = Locale.forLanguageTag("es-PE")
        val zone = ZoneId.of("America/Lima")
        val format = DateTimeFormatter.ofPattern("dd MMM · HH:mm", locale).withZone(zone)
        val date = Instant.parse(value)
        return format.format(date)
    } catch (_: DateTimeParseException) {
        return value
    }
}

internal fun reasonLabel(reason: String): String {
    return when (reason) {
        "AREA_CLOSED" -> "Área cerrada"
        "MISSING_SUPPLIES" -> "Faltan insumos"
        "SAFETY_RISK" -> "Riesgo de seguridad"
        "OTHER" -> "Otro motivo"
        else -> "Motivo no disponible"
    }
}

internal fun targetDateLabel(value: String): String {
    return try {
        val locale = Locale.forLanguageTag("es-PE")
        LocalDate.parse(value).format(DateTimeFormatter.ofPattern("dd MMM yyyy", locale))
    } catch (_: DateTimeParseException) {
        value
    }
}

internal fun notificationTypeLabel(type: String): String = when (type) {
    NotificationTypes.OBLIGATION_ASSIGNED -> "Actividad asignada"
    NotificationTypes.OBLIGATION_REASSIGNED -> "Actividad reasignada"
    NotificationTypes.CORRECTIVE_ACTION_ASSIGNED -> "Acción correctiva asignada"
    NotificationTypes.CORRECTIVE_ACTION_RETURNED -> "Acción correctiva devuelta"
    NotificationTypes.SYNC_REQUIRES_ATTENTION -> "Sincronización requiere atención"
    else -> "Aviso"
}

internal fun correctiveStateLabel(state: CorrectiveActionState): String = when (state) {
    CorrectiveActionState.ASSIGNED -> "Asignada"
    CorrectiveActionState.ATTENTION_SUBMITTED -> "Atención enviada"
    CorrectiveActionState.RETURNED -> "Devuelta para corrección"
    CorrectiveActionState.CLOSED -> "Cerrada"
}

internal fun correctiveStatusLabel(status: CorrectiveActionStatus): String = when (status) {
    CorrectiveActionStatus.ASSIGNED -> "Asignada"
    CorrectiveActionStatus.ATTENTION_SUBMITTED -> "Atención enviada"
    CorrectiveActionStatus.RETURNED -> "Devuelta para corrección"
    CorrectiveActionStatus.CLOSED -> "Cerrada"
    CorrectiveActionStatus.OVERDUE -> "Vencida"
}

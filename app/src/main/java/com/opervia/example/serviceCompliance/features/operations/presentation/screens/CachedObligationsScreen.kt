package com.opervia.example.serviceCompliance.features.operations.presentation.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.opervia.example.serviceCompliance.features.operations.domain.model.AssignedObligation
import com.opervia.example.serviceCompliance.features.operations.presentation.components.FieldCard
import com.opervia.example.serviceCompliance.features.operations.presentation.components.InfoNote
import com.opervia.example.serviceCompliance.features.operations.presentation.components.PrimaryAction

@Composable
internal fun CachedObligationsScreen(
    obligations: List<AssignedObligation>,
    onRetry: () -> Unit,
    onOpenObligation: (Long) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Obligaciones guardadas", style = MaterialTheme.typography.headlineSmall)
        }
        item {
            InfoNote("Vista local. Abre una actividad descargada para consultar o guardar sus pasos; los cambios quedan pendientes de sincronización.")
        }
        item { PrimaryAction("Reconectar", onRetry) }
        if (obligations.isEmpty()) {
            item { Text("Todavía no hay obligaciones guardadas en este dispositivo.") }
        }
        items(obligations, key = { it.id }) { obligation ->
            FieldCard {
                Text(obligation.title, style = MaterialTheme.typography.titleMedium)
                Text(obligation.siteName, style = MaterialTheme.typography.bodyMedium)
                Text(statusLabel(obligation.status), style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = { onOpenObligation(obligation.id) }) { Text("Ver detalle guardado") }
            }
        }
    }
}

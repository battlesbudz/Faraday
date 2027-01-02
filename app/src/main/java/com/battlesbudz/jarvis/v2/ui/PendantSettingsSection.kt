package com.battlesbudz.jarvis.v2.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.battlesbudz.jarvis.v2.pendant.PendantLinkOwner

@Composable
internal fun PendantSettingsSection(owner: PendantLinkOwner?) {
    if (owner == null) return
    val status by owner.status.collectAsState()
    Column(Modifier.padding(vertical = 8.dp)) {
        Text("Orbital pendant", style = MaterialTheme.typography.titleMedium)
        Text(status, style = MaterialTheme.typography.bodySmall)
        Button(onClick = { owner.connect() }) { Text("Connect pendant") }
        Button(onClick = { owner.startBench() }) { Text("Start 10-minute bench test") }
        Button(onClick = { owner.disconnect() }) { Text("Disconnect pendant") }
        Text(
            "To show phone notifications and control music on the pendant, turn on notification access for Faraday in Android settings. This is requested once.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

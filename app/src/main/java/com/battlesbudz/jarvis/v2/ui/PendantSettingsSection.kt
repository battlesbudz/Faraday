package com.battlesbudz.jarvis.v2.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.battlesbudz.jarvis.v2.pendant.PendantLinkPrefs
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
    val context = LocalContext.current
    var loopback by remember { mutableStateOf(PendantLinkPrefs.useLoopback(context)) }
    Column(Modifier.padding(vertical = 8.dp)) {
        Text("Orbital pendant", style = MaterialTheme.typography.titleMedium)
        Text(status, style = MaterialTheme.typography.bodySmall)
        Row {
            Switch(
                checked = loopback,
                onCheckedChange = {
                    loopback = it
                    PendantLinkPrefs.setUseLoopback(context, it)
                },
            )
            Text("Connect to the emulator on this phone", style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = { owner.connect() }) { Text("Connect pendant") }
        Button(onClick = { owner.startBench() }) { Text("Start 10-minute bench test") }
        Button(onClick = { owner.disconnect() }) { Text("Disconnect pendant") }
        Text(
            "To show phone notifications and control music on the pendant, turn on notification access for Faraday in Android settings. This is requested once.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

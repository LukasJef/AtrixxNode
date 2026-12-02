package org.atrixx.node.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.RowScope
import org.atrixx.node.server.ServerState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackTopBar(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        actions = actions,
    )
}

fun stateColor(s: ServerState): Color = when (s) {
    ServerState.RUNNING -> Color(0xFF3DDC84)
    ServerState.STARTING, ServerState.INSTALLING -> Color(0xFFFFC857)
    ServerState.STOPPING -> Color(0xFFFF9F43)
    ServerState.CRASHED -> Color(0xFFFF6B6B)
    ServerState.STOPPED -> Color(0xFF7A8594)
}

fun stateLabel(s: ServerState): String = when (s) {
    ServerState.RUNNING -> "Online"
    ServerState.STARTING -> "Starting"
    ServerState.INSTALLING -> "Installing"
    ServerState.STOPPING -> "Stopping"
    ServerState.CRASHED -> "Error"
    ServerState.STOPPED -> "Offline"
}

@Composable
fun StatusPill(s: ServerState) {
    Box(Modifier
        .background(stateColor(s).copy(alpha = 0.15f), RoundedCornerShape(50))
        .padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(stateLabel(s), color = stateColor(s), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun StatusDot(s: ServerState) {
    Box(Modifier.size(10.dp).background(stateColor(s), CircleShape))
}

fun Context.copyToClipboard(label: String, text: String) {
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(this, "Copied: $text", Toast.LENGTH_SHORT).show()
}

fun formatCount(n: Long): String = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0)
    n >= 1_000 -> "%.1fk".format(n / 1_000.0)
    else -> n.toString()
}

package com.eyescroll.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.eyescroll.AgentConsoleStore
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ActivityScreen(sessions: List<AgentConsoleStore.Session>, onClear: () -> Unit, padding: PaddingValues) = LazyColumn(
    Modifier.fillMaxSize(), contentPadding = padding
) {
    item(key = "title") {
        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            Heading("Activity", Modifier.weight(1f))
            if (sessions.isNotEmpty()) TextButton(onClear) { Text("Clear") }
        }
        Quiet(
            "What I heard and what I did. Kept only until the app closes.",
            Modifier.padding(start = 22.dp, end = 22.dp, top = 4.dp, bottom = 16.dp)
        )
    }
    if (sessions.isEmpty()) item(key = "empty") {
        Panel(Modifier.padding(horizontal = 22.dp)) {
            Text("Nothing yet", style = MaterialTheme.typography.titleMedium)
            Quiet("Start listening and say a command. It will show up here, so you can check what I understood.", Modifier.padding(top = 4.dp))
        }
    }
    items(sessions, key = { it.id }) { session ->
        SessionCard(session, Modifier.padding(start = 22.dp, end = 22.dp, bottom = 12.dp).animateItem())
    }
}

@Composable
private fun SessionCard(session: AgentConsoleStore.Session, modifier: Modifier) = Panel(modifier.animateContentSize()) {
    val time = remember(session.startedAtMillis) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(session.startedAtMillis)) }
    Row {
        Text("“${session.request}”", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Quiet(time, Modifier.padding(start = 12.dp))
    }
    Text(
        session.outcome.ifBlank { "Working on it" }, Modifier.padding(top = 4.dp),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary
    )
    if (session.replies.isNotEmpty()) {
        Spacer(Modifier.height(4.dp))
        Expandable("AI replies", if (session.replies.size == 1) "1 message" else "${session.replies.size} messages") {
            SelectionContainer {
                Column {
                    session.replies.forEach { reply ->
                        Text(reply.phase, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                        Text(reply.text, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

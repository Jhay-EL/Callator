package com.callator.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.callator.data.AiContextRepository
import com.callator.data.AiContextState
import com.callator.network.ReplyPromptSupport
import kotlinx.coroutines.delay

@Composable
fun AiContextScreen(
    contextState: AiContextState,
    onSelectProfile: (String) -> Unit,
    onCreateProfile: (title: String, initialContent: String) -> Unit,
    onRenameProfile: (id: String, newTitle: String) -> Unit,
    onUpdateContent: (id: String, content: String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    isKeyboardOpen: Boolean = false,
    modifier: Modifier = Modifier
) {
    val activeProfile = contextState.activeProfile
    var draftText by remember(activeProfile?.id) {
        mutableStateOf(activeProfile?.content.orEmpty())
    }
    var isSavingPending by remember(activeProfile?.id) { mutableStateOf(false) }
    var showNewDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }

    // Keep local draft synced if external profile switches or initializes
    LaunchedEffect(activeProfile?.id, activeProfile?.content) {
        val remote = activeProfile?.content.orEmpty()
        if (!isSavingPending && draftText != remote) {
            draftText = remote
        }
    }

    // Auto-save edits after a short typing pause
    LaunchedEffect(activeProfile?.id, draftText) {
        val targetId = activeProfile?.id ?: return@LaunchedEffect
        if (draftText == activeProfile.content) {
            isSavingPending = false
            return@LaunchedEffect
        }
        isSavingPending = true
        delay(300)
        onUpdateContent(targetId, draftText)
        isSavingPending = false
    }

    if (showNewDialog) {
        CreateProfileDialog(
            onDismiss = { showNewDialog = false },
            onCreate = { title, useTemplate ->
                val initial = if (useTemplate) AiContextRepository.JOB_INTERVIEW_TEMPLATE else ""
                onCreateProfile(title, initial)
                showNewDialog = false
            }
        )
    }

    if (showRenameDialog && activeProfile != null) {
        RenameProfileDialog(
            currentTitle = activeProfile.title,
            onDismiss = { showRenameDialog = false },
            onConfirm = { newTitle ->
                onRenameProfile(activeProfile.id, newTitle)
                showRenameDialog = false
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(bottom = if (isKeyboardOpen) 12.dp else 100.dp)
    ) {
        // Switchable Profile Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            contextState.profiles.forEach { profile ->
                val selected = profile.id == activeProfile?.id
                FilterChip(
                    selected = selected,
                    onClick = {
                        if (activeProfile != null && draftText != activeProfile.content) {
                            onUpdateContent(activeProfile.id, draftText)
                        }
                        onSelectProfile(profile.id)
                    },
                    leadingIcon = if (selected) {
                        {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    } else null,
                    label = {
                        Text(
                            text = profile.title,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                )
            }

            AssistChip(
                onClick = { showNewDialog = true },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = { Text("New") }
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Active Profile Controls + Template Action
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = activeProfile?.title ?: "AI Context",
                    style = MaterialTheme.typography.titleMediumEmphasized
                )
                Spacer(modifier = Modifier.width(8.dp))
                val trimmedLen = draftText.trim().length
                val overBudget = trimmedLen > ReplyPromptSupport.MAX_NOTEPAD_CHARS
                Surface(
                    color = if (overBudget) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = buildString {
                            append(if (isSavingPending) "Saving..." else "Saved")
                            append(" · $trimmedLen/${ReplyPromptSupport.MAX_NOTEPAD_CHARS}")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (overBudget) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            if (activeProfile != null) {
                IconButton(onClick = { showRenameDialog = true }) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "Rename profile",
                        modifier = Modifier.size(20.dp)
                    )
                }
                if (contextState.profiles.size > 1) {
                    IconButton(onClick = { onDeleteProfile(activeProfile.id) }) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Delete profile",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        if (draftText.isBlank() && activeProfile != null) {
            Spacer(modifier = Modifier.height(6.dp))
            FilledTonalButton(
                onClick = {
                    draftText = AiContextRepository.JOB_INTERVIEW_TEMPLATE
                    onUpdateContent(activeProfile.id, draftText)
                },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PostAdd,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Insert Job Interview Template")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = draftText,
            onValueChange = { draftText = it },
            placeholder = {
                Text(
                    "Write your personal details like a notepad (name, city/address, job experience, skills, hobbies, availability)...\n\nDuring Italian calls, AI will use this active profile to suggest replies on screen."
                )
            },
            shape = MaterialTheme.shapes.extraLarge,
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        )
    }
}

@Composable
private fun CreateProfileDialog(
    onDismiss: () -> Unit,
    onCreate: (title: String, useInterviewTemplate: Boolean) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var useTemplate by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New AI Context Profile") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Profile name") },
                    placeholder = { Text("e.g., Software Interview") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Start with Job Interview template",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = useTemplate,
                        onCheckedChange = { useTemplate = it }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(title, useTemplate) },
                enabled = title.trim().isNotEmpty()
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun RenameProfileDialog(
    currentTitle: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var title by remember { mutableStateOf(currentTitle) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename Profile") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Profile name") },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(title) },
                enabled = title.trim().isNotEmpty()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

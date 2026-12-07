package com.callator.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.callator.data.AiContextRepository
import com.callator.data.AiContextState
import com.callator.data.CallIntentionPreset
import com.callator.data.CallIntentionState
import com.callator.network.ReplyPromptSupport
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AiContextScreen(
    contextState: AiContextState,
    intentionState: CallIntentionState = CallIntentionState(emptyList()),
    onSelectProfile: (String) -> Unit,
    onCreateProfile: (title: String, initialContent: String) -> Unit,
    onRenameProfile: (id: String, newTitle: String) -> Unit,
    onUpdateContent: (id: String, content: String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onCreateIntention: (title: String, intentionText: String) -> Unit = { _, _ -> },
    onUpdateIntention: (id: String, title: String, intentionText: String) -> Unit = { _, _, _ -> },
    onDeleteIntention: (String) -> Unit = {},
    isKeyboardOpen: Boolean = false,
    modifier: Modifier = Modifier
) {
    var sectionIndex by rememberSaveable { mutableIntStateOf(0) }
    val sectionLabels = listOf("AI Notes", "Intentions")
    val sectionInteractions = remember { List(2) { MutableInteractionSource() } }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(bottom = if (isKeyboardOpen) 12.dp else 100.dp)
    ) {
        ButtonGroup(
            overflowIndicator = { menuState ->
                ButtonGroupDefaults.OverflowIndicator(menuState = menuState)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            sectionLabels.forEachIndexed { index, label ->
                customItem(
                    buttonGroupContent = {
                        ToggleButton(
                            checked = sectionIndex == index,
                            onCheckedChange = { if (it) sectionIndex = index },
                            shapes = if (index == 0) {
                                ButtonGroupDefaults.connectedLeadingButtonShapes()
                            } else {
                                ButtonGroupDefaults.connectedTrailingButtonShapes()
                            },
                            interactionSource = sectionInteractions[index],
                            modifier = Modifier
                                .weight(1f)
                                .animateWidth(sectionInteractions[index])
                        ) {
                            Text(label, maxLines = 1)
                        }
                    },
                    menuContent = {
                        DropdownMenuItem(text = { Text(label) }, onClick = { sectionIndex = index })
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (sectionIndex == 1) {
            IntentionsManagerContent(
                presets = intentionState.presets,
                onCreateIntention = onCreateIntention,
                onUpdateIntention = onUpdateIntention,
                onDeleteIntention = onDeleteIntention,
                modifier = Modifier.weight(1f)
            )
        } else {
            AiNotesManagerContent(
                contextState = contextState,
                onSelectProfile = onSelectProfile,
                onCreateProfile = onCreateProfile,
                onRenameProfile = onRenameProfile,
                onUpdateContent = onUpdateContent,
                onDeleteProfile = onDeleteProfile,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun AiNotesManagerContent(
    contextState: AiContextState,
    onSelectProfile: (String) -> Unit,
    onCreateProfile: (title: String, initialContent: String) -> Unit,
    onRenameProfile: (id: String, newTitle: String) -> Unit,
    onUpdateContent: (id: String, content: String) -> Unit,
    onDeleteProfile: (String) -> Unit,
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
        modifier = modifier.fillMaxSize()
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun IntentionsManagerContent(
    presets: List<CallIntentionPreset>,
    onCreateIntention: (title: String, intentionText: String) -> Unit,
    onUpdateIntention: (id: String, title: String, intentionText: String) -> Unit,
    onDeleteIntention: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var editingPreset by remember { mutableStateOf<CallIntentionPreset?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }

    if (showCreateDialog) {
        IntentionEditorDialog(
            dialogTitle = "New Call Intention",
            initialTitle = "",
            initialDetail = "",
            onDismiss = { showCreateDialog = false },
            onConfirm = { title, detail ->
                onCreateIntention(title, detail)
                showCreateDialog = false
            }
        )
    }

    editingPreset?.let { preset ->
        IntentionEditorDialog(
            dialogTitle = "Edit Call Intention",
            initialTitle = preset.title,
            initialDetail = preset.intentionText,
            onDismiss = { editingPreset = null },
            onConfirm = { title, detail ->
                onUpdateIntention(preset.id, title, detail)
                editingPreset = null
            }
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Saved Call Intentions",
                    style = MaterialTheme.typography.titleMediumEmphasized
                )
                Text(
                    text = "Quickly select why you're calling or answering before speaking.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            FilledTonalButton(
                onClick = { showCreateDialog = true },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("New")
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (presets.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(MaterialShapes.Cookie9Sided.toShape())
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Flag,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Text(
                        text = "No saved intentions yet",
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                    Text(
                        text = "Create reusable intentions like requesting a medical certificate or booking an appointment.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp, start = 24.dp, end = 24.dp)
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                itemsIndexed(presets, key = { _, item -> item.id }) { index, preset ->
                    SegmentedListItem(
                        onClick = { editingPreset = preset },
                        shapes = ListItemDefaults.segmentedShapes(index, presets.size),
                        colors = ListItemDefaults.segmentedColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        leadingContent = {
                            Icon(
                                imageVector = Icons.Default.Flag,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        supportingContent = if (preset.intentionText.isNotBlank() &&
                            !preset.intentionText.equals(preset.title, ignoreCase = true)
                        ) {
                            {
                                Text(
                                    text = preset.intentionText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else null,
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { editingPreset = preset }) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "Edit intention",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(onClick = { onDeleteIntention(preset.id) }) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Delete intention",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    ) {
                        Text(
                            text = preset.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IntentionEditorDialog(
    dialogTitle: String,
    initialTitle: String,
    initialDetail: String,
    onDismiss: () -> Unit,
    onConfirm: (title: String, detail: String) -> Unit
) {
    var title by remember { mutableStateOf(initialTitle) }
    var detail by remember { mutableStateOf(initialDetail) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(
                width = 0.8.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 10.dp, vertical = 12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 18.dp)
            ) {
                Text(
                    text = dialogTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(14.dp))

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(40) },
                    label = { Text("Short title") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = detail,
                    onValueChange = { detail = it.take(ReplyPromptSupport.MAX_INTENTION_CHARS) },
                    label = { Text("Intention for AI (optional)") },
                    minLines = 8,
                    maxLines = 12,
                    shape = MaterialTheme.shapes.large,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 216.dp, max = 320.dp)
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = "${detail.length}/${ReplyPromptSupport.MAX_INTENTION_CHARS}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.End)
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(title, detail) },
                        enabled = title.trim().isNotEmpty(),
                        shape = RoundedCornerShape(50)
                    ) {
                        Text("Save")
                    }
                }
            }
        }
    }
}

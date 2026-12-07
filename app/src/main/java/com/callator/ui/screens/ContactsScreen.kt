package com.callator.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.callator.data.ContactItem
import com.callator.ui.components.ContactPhotoAvatar
import kotlin.math.abs

private val OneUiAvatarPalette = listOf(
    Color(0xFF60BBE8),
    Color(0xFF7D93F2),
    Color(0xFF72CFA6),
    Color(0xFFA794F2),
    Color(0xFFE68BB5),
    Color(0xFFE6AE55),
)

private val OneUiFavoritesAmber = Color(0xFFF5B433)

@Composable
fun ContactsScreen(
    contacts: List<ContactItem>,
    onOpenContact: (ContactItem) -> Unit,
    modifier: Modifier = Modifier,
    activeProfileTitle: String = "",
    myProfilePhotoUri: String? = null,
    myProfileName: String? = null,
    onOpenAiNotes: () -> Unit = {},
    onOpenFavoritesSetup: () -> Unit = {},
    onHeaderCollapsedChange: (Boolean) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
) {
    val isHeaderCollapsed by remember {
        derivedStateOf {
            (listState.firstVisibleItemIndex > 0) || (listState.firstVisibleItemScrollOffset > 90)
        }
    }

    LaunchedEffect(isHeaderCollapsed) {
        onHeaderCollapsedChange(isHeaderCollapsed)
    }

    val favoriteContacts = remember(contacts) {
        contacts.filter { (_, _, _, _, isStarred) -> isStarred }
    }

    val groupedContacts = remember(contacts) {
        val grouped = contacts.groupBy { (_, name) ->
            val firstChar = name.trim().firstOrNull()?.uppercaseChar()
            if ((firstChar != null) && firstChar.isLetter()) {
                firstChar.toString()
            } else {
                "#"
            }
        }
        grouped.entries
            .asSequence()
            .sortedWith(
                compareBy<Map.Entry<String, List<ContactItem>>> { (key) -> key == "#" }
                    .thenBy { (key) -> key },
            )
            .map { (key, value) -> key to value }
            .toList()
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 132.dp),
    ) {
        item(key = "oneui_contacts_header") {
            OneUiContactsLargeHeader(count = contacts.size)
        }

        // Favorites Card or Starred Contacts Sheet
        if (favoriteContacts.isEmpty()) {
            item(key = "oneui_favorites_empty") {
                OneUiActionPillCard(
                    badgeColor = OneUiFavoritesAmber,
                    badgeContent = {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    title = "Add your favorite contacts",
                    onClick = onOpenFavoritesSetup,
                )
                Spacer(modifier = Modifier.height(14.dp))
            }
        } else {
            item(key = "oneui_favorites_label") {
                OneUiSectionLabel("Favorites")
            }
            itemsIndexed(
                items = favoriteContacts,
                key = { _, (id) -> "fav_$id" },
            ) { index, contact ->
                OneUiContactSheetItem(
                    index = index,
                    totalCount = favoriteContacts.size,
                    contact = contact,
                    showStarBadge = true,
                    onClick = { onOpenContact(contact) },
                )
            }
            item(key = "oneui_favorites_spacer") {
                Spacer(modifier = Modifier.height(14.dp))
            }
        }

        // My profile -> links to active AI Notes profile with device profile picture if available
        item(key = "oneui_my_profile_section") {
            val profileLabel = activeProfileTitle.ifBlank { myProfileName ?: "AI Notes Profile" }
            OneUiSectionLabel("My profile")
            OneUiActionPillCard(
                badgeColor = Color(0xFF060608),
                badgeContent = {
                    if (!myProfilePhotoUri.isNullOrBlank()) {
                        ContactPhotoAvatar(
                            name = profileLabel,
                            photoUri = myProfilePhotoUri,
                            size = 38.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                },
                title = profileLabel,
                onClick = onOpenAiNotes,
            )
            Spacer(modifier = Modifier.height(14.dp))
        }

        if (contacts.isEmpty()) {
            item(key = "oneui_contacts_empty") {
                ContactsEmptyState(
                    title = "No contacts loaded",
                    subtitle = "Grant Contacts permission in Setup Status to browse and dial contacts.",
                )
            }
        } else {
            groupedContacts.forEach { (letter, groupItems) ->
                item(key = "letter_header_$letter") {
                    OneUiSectionLabel(letter)
                }
                itemsIndexed(
                    items = groupItems,
                    key = { _, (id) -> "contact_${letter}_$id" },
                ) { index, contact ->
                    OneUiContactSheetItem(
                        index = index,
                        totalCount = groupItems.size,
                        contact = contact,
                        onClick = { onOpenContact(contact) },
                    )
                }
                item(key = "letter_spacer_$letter") {
                    Spacer(modifier = Modifier.height(10.dp))
                }
            }
        }
    }
}

@Composable
fun ContactSearchOverlay(
    contacts: List<ContactItem>,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenContact: (ContactItem) -> Unit,
    onCallContact: (ContactItem) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    val filtered = remember(contacts, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) {
            contacts
        } else {
            val digitsQuery = q.filter { it.isDigit() || (it == '+') }
            contacts.filter { (_, name, phoneNumber) ->
                name.lowercase().contains(q) ||
                    phoneNumber.lowercase().contains(q) ||
                    (digitsQuery.isNotEmpty() &&
                        phoneNumber.filter { it.isDigit() || (it == '+') }.contains(digitsQuery))
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Close search",
                )
            }
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Search contacts") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search")
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(50),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                ),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (filtered.isEmpty()) {
            ContactsEmptyState(
                title = if (contacts.isEmpty()) "No contacts loaded" else "No matching contacts",
                subtitle = if (contacts.isEmpty()) {
                    "Grant Contacts permission in Setup Status to search phone contacts."
                } else {
                    "Try a different name or phone number."
                },
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp),
            ) {
                itemsIndexed(filtered, key = { _, (id) -> "search_$id" }) { index, contact ->
                    OneUiContactSheetItem(
                        index = index,
                        totalCount = filtered.size,
                        contact = contact,
                        showSublineAndCall = true,
                        onClick = { onOpenContact(contact) },
                    ) { onCallContact(contact) }
                }
            }
        }
    }
}

@Composable
private fun OneUiContactsLargeHeader(count: Int) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 28.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Phone",
            style = MaterialTheme.typography.headlineLargeEmphasized.copy(
                fontSize = 32.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (count == 1) "1 contact" else "$count contacts",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OneUiSectionLabel(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
    )
}

@Composable
private fun OneUiActionPillCard(
    badgeColor: Color,
    badgeContent: @Composable () -> Unit,
    title: String,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(26.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(badgeColor),
                contentAlignment = Alignment.Center,
            ) {
                badgeContent()
            }
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OneUiContactSheetItem(
    index: Int,
    totalCount: Int,
    contact: ContactItem,
    showStarBadge: Boolean = false,
    showSublineAndCall: Boolean = false,
    onClick: () -> Unit,
    onQuickCall: () -> Unit = onClick,
) {
    val cornerRadius = 26.dp
    val shape = when {
        totalCount == 1 -> RoundedCornerShape(cornerRadius)
        index == 0 -> RoundedCornerShape(topStart = cornerRadius, topEnd = cornerRadius)
        index == (totalCount - 1) -> RoundedCornerShape(bottomStart = cornerRadius, bottomEnd = cornerRadius)
        else -> RectangleShape
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = shape,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (index > 0) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    modifier = Modifier.padding(horizontal = 18.dp),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onClick)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ContactPhotoAvatar(
                    name = contact.name,
                    photoUri = contact.photoThumbnailUri ?: contact.photoUri,
                    size = 38.dp,
                )

                Spacer(modifier = Modifier.width(16.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = contact.name,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (showSublineAndCall) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "${contact.phoneNumber} • ${contact.typeLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (showStarBadge) {
                    Icon(
                        imageVector = Icons.Default.Star,
                        contentDescription = null,
                        tint = OneUiFavoritesAmber,
                        modifier = Modifier.size(16.dp),
                    )
                } else if (showSublineAndCall) {
                    IconButton(onClick = onQuickCall) {
                        Icon(
                            imageVector = Icons.Default.Call,
                            contentDescription = "Call ${contact.name}",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

internal fun oneUiAvatarColor(name: String): Color =
    OneUiAvatarPalette[abs(name.hashCode()) % OneUiAvatarPalette.size]

internal fun extractInitials(name: String): String {
    val words = name.trim()
        .split(Regex("\\s+"))
        .filter { it.isNotBlank() }
    if (words.isEmpty()) return "#"
    val first = words.first().firstOrNull()?.uppercaseChar() ?: return "#"
    if (!first.isLetter()) return "#"
    if (words.size == 1) return first.toString()
    val last = words.last().firstOrNull()?.uppercaseChar()
    return if ((last != null) && last.isLetter()) "$first$last" else first.toString()
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ContactsEmptyState(
    title: String,
    subtitle: String,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 48.dp, bottom = 96.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(MaterialShapes.Cookie9Sided.toShape())
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Contacts,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp),
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMediumEmphasized,
                modifier = Modifier.padding(top = 14.dp),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp, start = 24.dp, end = 24.dp),
            )
        }
    }
}

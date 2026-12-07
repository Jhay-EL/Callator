package com.callator.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.core.net.toUri
import com.callator.data.CallDirection
import com.callator.data.ContactDetailsData
import com.callator.data.ContactItem
import com.callator.data.ContactLabeledValue
import com.callator.data.ContactsRepository
import com.callator.data.SavedCallRecord
import com.callator.telecom.RecentCallItem
import com.callator.ui.components.CallRecordDetailSheet
import com.callator.ui.components.OneUiPopupMenu
import com.callator.ui.components.OneUiPopupMenuDivider
import com.callator.ui.components.OneUiPopupMenuItem
import com.callator.ui.components.rememberContactPhotoBitmap
import java.text.DateFormat
import java.util.Date

private val OneUiMessageBlue = Color(0xFF38BDF8)
private val OneUiFavoriteAmber = Color(0xFFF5B433)

private data class ContactHistoryEntry(
    val number: String,
    val type: Int,
    val timestampMillis: Long,
    val durationSeconds: Long,
    val savedRecord: SavedCallRecord?,
)

@Composable
fun ContactDetailScreen(
    contact: ContactItem,
    allContactEntries: List<ContactItem>,
    contactsRepository: ContactsRepository,
    recentCalls: List<RecentCallItem>,
    savedRecords: List<SavedCallRecord>,
    onBack: () -> Unit,
    onCallNumber: (String) -> Unit,
    onDeleteSavedRecord: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val relatedEntries = remember(allContactEntries, contact) {
        allContactEntries.filter { (_, name, _, _, _, contactId) ->
            ((contact.contactId > 0L) && (contactId == contact.contactId)) ||
                name.equals(contact.name, ignoreCase = true)
        }.ifEmpty { listOf(contact) }
    }
    val details = remember(contact, relatedEntries, contactsRepository) {
        contactsRepository.loadContactDetails(contact, relatedEntries)
    }

    val primaryPhone = details.phones.firstOrNull()
        ?: ContactLabeledValue(value = contact.phoneNumber, typeLabel = contact.typeLabel)
    val secondaryPhones = if (details.phones.size > 1) details.phones.drop(1) else emptyList()
    val primaryEmail = details.emails.firstOrNull()?.value

    val contactDigits = remember(details.phones) {
        details.phones.mapNotNull { (value) ->
            value.filter { it.isDigit() }.takeIf { it.isNotEmpty() }
        }
    }
    val matchingHistory = remember(contactDigits, recentCalls, savedRecords) {
        buildContactHistory(
            contactDigits = contactDigits,
            recentCalls = recentCalls,
            savedRecords = savedRecords,
        )
    }

    var showHistorySheet by remember { mutableStateOf(value = false) }
    var showPhotoPreview by remember { mutableStateOf(value = false) }
    var selectedSavedRecord by remember { mutableStateOf<SavedCallRecord?>(null) }
    var showMoreMenu by remember { mutableStateOf(value = false) }

    val heroPhotoUri = remember(contact, relatedEntries) {
        relatedEntries.firstNotNullOfOrNull { (_, _, _, _, _, _, _, photoUri, photoThumbnailUri) ->
            photoUri ?: photoThumbnailUri
        } ?: contact.photoUri
            ?: contact.photoThumbnailUri
    }
    val heroPhotoBitmap = rememberContactPhotoBitmap(photoUri = heroPhotoUri, maxDimPx = 1024)
    val initials = remember(contact.name) { extractInitials(contact.name) }
    val avatarColor = remember(contact.name) { oneUiAvatarColor(contact.name) }
    val lookupUri = remember(contact, contactsRepository) {
        contactsRepository.getContactLookupUri(contact)
    }

    if (showPhotoPreview && (heroPhotoBitmap != null)) {
        Dialog(
            onDismissRequest = { showPhotoPreview = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.94f))
                    .clickable { showPhotoPreview = false },
            ) {
                Image(
                    bitmap = heroPhotoBitmap,
                    contentDescription = contact.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                )
                IconButton(
                    onClick = { showPhotoPreview = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close photo",
                        tint = Color.White,
                    )
                }
            }
        }
    }

    selectedSavedRecord?.let { record ->
        CallRecordDetailSheet(
            record = record,
            onDismiss = { selectedSavedRecord = null },
            onCallBack = { number ->
                selectedSavedRecord = null
                onCallNumber(number)
            },
            onDelete = onDeleteSavedRecord,
        )
    }

    if (showHistorySheet) {
        ContactHistoryBottomSheet(
            contactName = contact.name,
            entries = matchingHistory,
            onDismiss = { showHistorySheet = false },
            onSelectSavedRecord = { rec ->
                showHistorySheet = false
                selectedSavedRecord = rec
            },
        ) { number ->
            showHistorySheet = false
            onCallNumber(number)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 126.dp),
        ) {
            item(key = "top_back_bar") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Default.ChevronLeft,
                            contentDescription = "Back",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }
            }

            item(key = "hero_card") {
                OneUiContactHeroCard(
                    name = contact.name,
                    organization = details.organization,
                    primaryPhone = primaryPhone,
                    photoBitmap = heroPhotoBitmap,
                    initials = initials,
                    avatarColor = avatarColor,
                    hasEmail = !primaryEmail.isNullOrBlank(),
                    onPhotoClick = {
                        if (heroPhotoBitmap != null) {
                            showPhotoPreview = true
                        }
                    },
                    onCallPrimary = { onCallNumber(primaryPhone.value) },
                    onMessagePrimary = { launchSmsIntent(context, primaryPhone.value) },
                    onSecondaryAction = {
                        if (!primaryEmail.isNullOrBlank()) {
                            launchEmailIntent(context, primaryEmail)
                        } else {
                            copyToClipboard(context, primaryPhone.value)
                        }
                    },
                ) { copyToClipboard(context, primaryPhone.value) }
            }

            val hasSecondaryDetails = secondaryPhones.isNotEmpty() ||
                details.emails.isNotEmpty() ||
                details.addresses.isNotEmpty() ||
                details.events.isNotEmpty() ||
                details.groups.isNotEmpty() ||
                !details.note.isNullOrBlank()

            item(key = "details_card") {
                Spacer(modifier = Modifier.height(14.dp))
                OneUiContactDetailsCard(
                    primaryPhone = primaryPhone,
                    secondaryPhones = secondaryPhones,
                    details = details,
                    includePrimaryPhone = !hasSecondaryDetails,
                    onCallNumber = onCallNumber,
                    onMessageNumber = { number -> launchSmsIntent(context, number) },
                    onEmail = { email -> launchEmailIntent(context, email) },
                    onOpenAddress = { address -> launchMapIntent(context, address) },
                ) { value -> copyToClipboard(context, value) }
            }

            item(key = "history_pill") {
                Spacer(modifier = Modifier.height(22.dp))
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        onClick = { showHistorySheet = true },
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(50),
                        modifier = Modifier
                            .widthIn(min = 176.dp)
                            .height(46.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 32.dp),
                        ) {
                            Text(
                                text = "History",
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }

        // Bottom dark gradient scrim + floating One UI action bar (Favorites / Edit / Share / More)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .zIndex(1f),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(126.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0xCC0B0B0D),
                                Color(0xFF0B0B0D),
                            ),
                        ),
                    ),
            )

            OneUiContactBottomBar(
                isStarred = contact.isStarred,
                showMoreMenu = showMoreMenu,
                onDismissMore = { showMoreMenu = false },
                onFavoritesClick = {
                    openSystemContact(context, lookupUri, primaryPhone.value)
                },
                onEditClick = {
                    editSystemContact(context, lookupUri, contact.name, primaryPhone.value)
                },
                onShareClick = {
                    shareContactText(context, contact.name, details)
                },
                onMoreClick = { showMoreMenu = true },
                onCopyNumber = {
                    showMoreMenu = false
                    copyToClipboard(context, primaryPhone.value)
                },
                onOpenInContacts = {
                    showMoreMenu = false
                    openSystemContact(context, lookupUri, primaryPhone.value)
                },
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(bottom = 14.dp),
            )
        }
    }
}

@Composable
private fun OneUiContactHeroCard(
    name: String,
    organization: String?,
    primaryPhone: ContactLabeledValue,
    photoBitmap: ImageBitmap?,
    initials: String,
    avatarColor: Color,
    hasEmail: Boolean,
    onPhotoClick: () -> Unit,
    onCallPrimary: () -> Unit,
    onMessagePrimary: () -> Unit,
    onSecondaryAction: () -> Unit,
    onCopyPrimary: () -> Unit,
) {
    val cardBg = MaterialTheme.colorScheme.surfaceContainerLow

    Surface(
        color = cardBg,
        shape = RoundedCornerShape(26.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (photoBitmap != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(236.dp)
                        .clickable(onClick = onPhotoClick),
                ) {
                    Image(
                        bitmap = photoBitmap,
                        contentDescription = name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(88.dp)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        cardBg.copy(alpha = 0.72f),
                                        cardBg,
                                    ),
                                ),
                            ),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 22.dp,
                        end = 22.dp,
                        top = if (photoBitmap != null) 4.dp else 20.dp,
                        bottom = 20.dp,
                    ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.headlineMediumEmphasized.copy(
                                fontSize = 26.sp,
                                lineHeight = 32.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!organization.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = organization,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onCopyPrimary)
                                .padding(vertical = 2.dp),
                        ) {
                            Text(
                                text = "${primaryPhone.typeLabel} ${primaryPhone.value}",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = "Copy number",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }

                    if (photoBitmap == null) {
                        Spacer(modifier = Modifier.width(16.dp))

                        Box(
                            modifier = Modifier
                                .size(58.dp)
                                .clip(CircleShape)
                                .background(avatarColor),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = initials,
                                fontSize = if (initials.length > 1) 20.sp else 23.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OneUiQuickCircleAction(
                        icon = Icons.Default.Call,
                        contentDescription = "Call ${primaryPhone.value}",
                        iconTint = MaterialTheme.colorScheme.primary,
                        onClick = onCallPrimary,
                    )
                    OneUiQuickCircleAction(
                        icon = Icons.Default.ChatBubble,
                        contentDescription = "Message ${primaryPhone.value}",
                        iconTint = OneUiMessageBlue,
                        onClick = onMessagePrimary,
                    )
                    OneUiQuickCircleAction(
                        icon = if (hasEmail) Icons.Default.Email else Icons.Default.ContentCopy,
                        contentDescription = if (hasEmail) "Email contact" else "Copy phone number",
                        iconTint = Color(0xFFE5E7EB),
                        onClick = onSecondaryAction,
                    )
                }
            }
        }
    }
}

@Composable
private fun OneUiQuickCircleAction(
    icon: ImageVector,
    contentDescription: String,
    iconTint: Color,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.size(44.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun OneUiContactDetailsCard(
    primaryPhone: ContactLabeledValue,
    secondaryPhones: List<ContactLabeledValue>,
    details: ContactDetailsData,
    includePrimaryPhone: Boolean,
    onCallNumber: (String) -> Unit,
    onMessageNumber: (String) -> Unit,
    onEmail: (String) -> Unit,
    onOpenAddress: (String) -> Unit,
    onCopyValue: (String) -> Unit,
) {
    val rows = mutableListOf<@Composable () -> Unit>()

    if (includePrimaryPhone) {
        rows += {
            OneUiDetailRow(
                label = primaryPhone.typeLabel,
                value = primaryPhone.value,
                numericValue = true,
                onClick = { onCopyValue(primaryPhone.value) },
                trailingContent = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = { onCallNumber(primaryPhone.value) }) {
                            Icon(
                                imageVector = Icons.Default.Call,
                                contentDescription = "Call ${primaryPhone.value}",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(onClick = { onMessageNumber(primaryPhone.value) }) {
                            Icon(
                                imageVector = Icons.Default.ChatBubble,
                                contentDescription = "Message ${primaryPhone.value}",
                                tint = OneUiMessageBlue,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                },
            )
        }
    }

    secondaryPhones.forEach { (value, typeLabel) ->
        rows += {
            OneUiDetailRow(
                label = typeLabel,
                value = value,
                numericValue = true,
                onClick = { onCopyValue(value) },
                trailingContent = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = { onCallNumber(value) }) {
                            Icon(
                                imageVector = Icons.Default.Call,
                                contentDescription = "Call $value",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(onClick = { onMessageNumber(value) }) {
                            Icon(
                                imageVector = Icons.Default.ChatBubble,
                                contentDescription = "Message $value",
                                tint = OneUiMessageBlue,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                    }
                },
            )
        }
    }

    details.emails.forEach { (value, typeLabel) ->
        rows += {
            OneUiDetailRow(
                label = typeLabel,
                value = value,
                onClick = { onEmail(value) },
                trailingContent = {
                    IconButton(onClick = { onEmail(value) }) {
                        Icon(
                            imageVector = Icons.Default.Email,
                            contentDescription = "Email $value",
                            tint = Color(0xFFE5E7EB),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                },
            )
        }
    }

    details.addresses.forEach { (value, typeLabel) ->
        rows += {
            OneUiDetailRow(
                label = typeLabel,
                value = value,
                onClick = { onOpenAddress(value) },
                trailingContent = {
                    IconButton(onClick = { onOpenAddress(value) }) {
                        Icon(
                            imageVector = Icons.Default.LocationOn,
                            contentDescription = "Open address in maps",
                            tint = Color(0xFFE5E7EB),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                },
            )
        }
    }

    details.events.forEach { (value, typeLabel) ->
        rows += {
            OneUiDetailRow(
                label = typeLabel,
                value = value,
                onClick = { onCopyValue(value) },
                trailingContent = {
                    Icon(
                        imageVector = Icons.Default.CalendarToday,
                        contentDescription = null,
                        tint = Color(0xFFE5E7EB),
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .size(18.dp),
                    )
                },
            )
        }
    }

    if (details.groups.isNotEmpty()) {
        val groupText = details.groups.joinToString(", ")
        rows += {
            OneUiDetailRow(
                label = "Groups",
                value = groupText,
                onClick = { onCopyValue(groupText) },
            )
        }
    }

    if (!details.note.isNullOrBlank()) {
        val noteText = details.note
        rows += {
            OneUiDetailRow(
                label = "Notes",
                value = noteText,
                onClick = { onCopyValue(noteText) },
            )
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(26.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            rows.forEachIndexed { index, rowContent ->
                if (index > 0) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
                rowContent()
            }
        }
    }
}

@Composable
private fun OneUiDetailRow(
    label: String,
    value: String,
    numericValue: Boolean = false,
    onClick: () -> Unit,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    fontFeatureSettings = if (numericValue) "tnum" else "normal",
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        if (trailingContent != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailingContent()
        }
    }
}

@Composable
private fun OneUiContactBottomBar(
    isStarred: Boolean,
    showMoreMenu: Boolean,
    onDismissMore: () -> Unit,
    onFavoritesClick: () -> Unit,
    onEditClick: () -> Unit,
    onShareClick: () -> Unit,
    onMoreClick: () -> Unit,
    onCopyNumber: () -> Unit,
    onOpenInContacts: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.10f)),
        shadowElevation = 12.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OneUiBottomActionButton(
                icon = if (isStarred) Icons.Default.Star else Icons.Default.StarOutline,
                label = "Favorites",
                iconTint = if (isStarred) OneUiFavoriteAmber else MaterialTheme.colorScheme.onSurface,
                onClick = onFavoritesClick,
            )
            OneUiBottomActionButton(
                icon = Icons.Default.Edit,
                label = "Edit",
                onClick = onEditClick,
            )
            OneUiBottomActionButton(
                icon = Icons.Default.Share,
                label = "Share",
                onClick = onShareClick,
            )
            Box {
                OneUiBottomActionButton(
                    icon = Icons.Default.MoreVert,
                    label = "More",
                    onClick = onMoreClick,
                )
                OneUiPopupMenu(
                    expanded = showMoreMenu,
                    onDismissRequest = onDismissMore,
                    minWidth = 212.dp,
                    maxWidth = 248.dp,
                    offset = DpOffset(0.dp, (-6).dp),
                ) {
                    OneUiPopupMenuItem(
                        title = "Copy number",
                        icon = Icons.Default.ContentCopy,
                        iconTint = Color(0xFF60BBE8),
                        onClick = onCopyNumber,
                    )
                    OneUiPopupMenuDivider()
                    OneUiPopupMenuItem(
                        title = "Open in Contacts",
                        icon = Icons.AutoMirrored.Filled.OpenInNew,
                        iconTint = MaterialTheme.colorScheme.primary,
                        onClick = onOpenInContacts,
                    )
                }
            }
        }
    }
}

@Composable
private fun OneUiBottomActionButton(
    icon: ImageVector,
    label: String,
    iconTint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = iconTint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContactHistoryBottomSheet(
    contactName: String,
    entries: List<ContactHistoryEntry>,
    onDismiss: () -> Unit,
    onSelectSavedRecord: (SavedCallRecord) -> Unit,
    onCallNumber: (String) -> Unit,
) {
    @Suppress("DEPRECATION")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                text = "History · $contactName",
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(14.dp))

            if (entries.isEmpty()) {
                Text(
                    text = "No recent calls or transcripts for this contact yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 20.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    itemsIndexed(entries) { index, (number, type, timestampMillis, durationSeconds, savedRecord) ->
                        val shape = when {
                            entries.size == 1 -> RoundedCornerShape(20.dp)
                            index == 0 -> RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                            index == entries.lastIndex -> RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
                            else -> RectangleShape
                        }
                        val icon = when (type) {
                            CallLog.Calls.OUTGOING_TYPE -> Icons.AutoMirrored.Filled.CallMade
                            CallLog.Calls.MISSED_TYPE -> Icons.AutoMirrored.Filled.CallMissed
                            else -> Icons.AutoMirrored.Filled.CallReceived
                        }
                        val tint = when (type) {
                            CallLog.Calls.OUTGOING_TYPE -> MaterialTheme.colorScheme.primary
                            CallLog.Calls.MISSED_TYPE -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        val dateText = remember(timestampMillis) {
                            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                                .format(Date(timestampMillis))
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = shape,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column {
                                if (index > 0) {
                                    HorizontalDivider(
                                        thickness = 0.5.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (savedRecord != null) {
                                                onSelectSavedRecord(savedRecord)
                                            } else {
                                                onCallNumber(number)
                                            }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = tint,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = dateText,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = buildString {
                                                append(number)
                                                if (durationSeconds > 0L) {
                                                    append(" · ${durationSeconds}s")
                                                }
                                                if (savedRecord?.hasTranscript == true) {
                                                    append(" · Transcript")
                                                }
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(onClick = { onCallNumber(number) }) {
                                        Icon(
                                            imageVector = Icons.Default.Call,
                                            contentDescription = "Call $number",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildContactHistory(
    contactDigits: List<String>,
    recentCalls: List<RecentCallItem>,
    savedRecords: List<SavedCallRecord>,
): List<ContactHistoryEntry> {
    if (contactDigits.isEmpty()) return emptyList()

    fun matchesContact(rawNumber: String): Boolean {
        val digits = rawNumber.filter { it.isDigit() }
        return digits.isNotEmpty() && contactDigits.any { target ->
            val minLen = minOf(digits.length, target.length)
            if (minLen >= 6) {
                digits.endsWith(target) || target.endsWith(digits)
            } else {
                digits == target
            }
        }
    }

    val matchedRecordIds = HashSet<String>()
    val systemItems = recentCalls
        .asSequence()
        .filter { (number) -> matchesContact(number) }
        .map { (number, _, type, timestampMillis, durationSeconds) ->
            val match = savedRecords.firstOrNull { (_, phoneNumber, _, _, startedAtMillis) ->
                matchesContact(phoneNumber) &&
                    (kotlin.math.abs(startedAtMillis - timestampMillis) <= 120_000L)
            }
            match?.let { (id) -> matchedRecordIds.add(id) }
            ContactHistoryEntry(
                number = number,
                type = type,
                timestampMillis = timestampMillis,
                durationSeconds = durationSeconds,
                savedRecord = match,
            )
        }
        .toList()

    val unmatchedSaved = savedRecords
        .asSequence()
        .filter { (id, phoneNumber) -> matchesContact(phoneNumber) && !matchedRecordIds.contains(id) }
        .map { rec ->
            ContactHistoryEntry(
                number = rec.phoneNumber,
                type = if (rec.direction == CallDirection.OUTGOING) {
                    CallLog.Calls.OUTGOING_TYPE
                } else {
                    CallLog.Calls.INCOMING_TYPE
                },
                timestampMillis = rec.startedAtMillis,
                durationSeconds = rec.durationSeconds,
                savedRecord = rec,
            )
        }
        .toList()

    return (systemItems + unmatchedSaved).sortedByDescending { (_, _, timestampMillis) -> timestampMillis }
}

private fun copyToClipboard(context: Context, value: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    @Suppress("UsePropertyAccessSyntax")
    clipboard?.setPrimaryClip(ClipData.newPlainText("Contact detail", value))
    Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
}

private fun launchSmsIntent(context: Context, phoneNumber: String) {
    val intent = Intent(Intent.ACTION_SENDTO, "smsto:${Uri.encode(phoneNumber)}".toUri())
    runCatching { context.startActivity(intent) }
        .onFailure {
            Toast.makeText(context, "No messaging app available", Toast.LENGTH_SHORT).show()
        }
}

private fun launchEmailIntent(context: Context, email: String) {
    val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", email, null))
    runCatching { context.startActivity(intent) }
        .onFailure {
            Toast.makeText(context, "No email app available", Toast.LENGTH_SHORT).show()
        }
}

private fun launchMapIntent(context: Context, address: String) {
    val intent = Intent(Intent.ACTION_VIEW, "geo:0,0?q=${Uri.encode(address)}".toUri())
    runCatching { context.startActivity(intent) }
        .onFailure {
            copyToClipboard(context, address)
        }
}

private fun openSystemContact(context: Context, lookupUri: Uri?, fallbackPhone: String) {
    val intent = if (lookupUri != null) {
        Intent(Intent.ACTION_VIEW, lookupUri)
    } else {
        Intent(Intent.ACTION_INSERT_OR_EDIT).apply {
            type = ContactsContract.Contacts.CONTENT_ITEM_TYPE
            putExtra(ContactsContract.Intents.Insert.PHONE, fallbackPhone)
        }
    }
    runCatching { context.startActivity(intent) }
        .onFailure {
            Toast.makeText(context, "No Contacts app available", Toast.LENGTH_SHORT).show()
        }
}

private fun editSystemContact(
    context: Context,
    lookupUri: Uri?,
    name: String,
    fallbackPhone: String,
) {
    val intent = if (lookupUri != null) {
        Intent(Intent.ACTION_EDIT, lookupUri).apply {
            putExtra("finishActivityOnSaveCompleted", true)
        }
    } else {
        Intent(Intent.ACTION_INSERT_OR_EDIT).apply {
            type = ContactsContract.Contacts.CONTENT_ITEM_TYPE
            putExtra(ContactsContract.Intents.Insert.NAME, name)
            putExtra(ContactsContract.Intents.Insert.PHONE, fallbackPhone)
            putExtra("finishActivityOnSaveCompleted", true)
        }
    }
    runCatching { context.startActivity(intent) }
        .onFailure {
            Toast.makeText(context, "No Contacts app available", Toast.LENGTH_SHORT).show()
        }
}

private fun shareContactText(
    context: Context,
    name: String,
    details: ContactDetailsData,
) {
    val summary = buildString {
        appendLine(name)
        details.phones.forEach { (value, typeLabel) -> appendLine("$typeLabel: $value") }
        details.emails.forEach { (value, typeLabel) -> appendLine("$typeLabel: $value") }
    }.trim()
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, name)
        putExtra(Intent.EXTRA_TEXT, summary)
    }
    runCatching { context.startActivity(Intent.createChooser(shareIntent, "Share contact")) }
}

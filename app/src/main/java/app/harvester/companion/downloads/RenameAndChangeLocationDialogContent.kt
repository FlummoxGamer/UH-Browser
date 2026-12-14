package app.harvester.companion.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.harvester.companion.R
import app.harvester.companion.core.downloads.UhStreamQualityVariant
import app.harvester.companion.data.downloads.UhRenameFileError
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.uhIconPainter
import java.io.File
import java.util.Locale

// --- Section: RenameAndStreamDownloadDialogContent ---

@Composable
fun RenameAndChangeLocationDialogContent(
    dialogState: RenameAndChangeLocationDialogState,
    friendlyPath: String,
    title: String,
    qualityVariants: List<UhStreamQualityVariant> = emptyList(),
    isProbingQualities: Boolean = false,
    selectedVariantId: String = "",
    onSelectVariant: ((UhStreamQualityVariant) -> Unit)? = null,
    onFileNameChange: (String) -> Unit,
    onRememberChange: (Boolean) -> Unit,
    onDirectorySelect: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val extension = File(dialogState.fileName).extension
    val initialBaseName = remember { File(dialogState.fileName).nameWithoutExtension }

    var fileNameState by remember {
        mutableStateOf(TextFieldValue(text = initialBaseName, selection = TextRange(0, initialBaseName.length)))
    }

    val focusRequester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }

    LaunchedEffect(isFocused) {
        if (isFocused) {
            val text = fileNameState.text
            fileNameState = fileNameState.copy(selection = TextRange(0, text.length))
        }
    }

    val videoVariants = remember(qualityVariants) { qualityVariants.filter { !it.isAudioTrack } }
    val audioVariants = remember(qualityVariants) { qualityVariants.filter { it.isAudioTrack } }
    var selectedTabIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(selectedVariantId, qualityVariants) {
        val active = qualityVariants.firstOrNull { it.id == selectedVariantId }
        if (active != null) {
            selectedTabIndex = if (active.isAudioTrack && audioVariants.isNotEmpty()) 1 else 0
        } else if (videoVariants.isEmpty() && audioVariants.isNotEmpty()) {
            selectedTabIndex = 1
        }
    }

    val currentError: UhRenameFileError? =
        when {
            fileNameState.text.contains("/") || fileNameState.text.contains("\u0000") -> UhRenameFileError.InvalidFileName
            else -> null
        }

    val trimmedBaseName = fileNameState.text.trim()
    val fullName = if (extension.isEmpty()) trimmedBaseName else "$trimmedBaseName.$extension"
    val isConfirmEnabled = enableConfirmButton(fileName = fullName)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.Start,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )

            Spacer(modifier = Modifier.height(14.dp))

            OutlinedTextField(
                value = fileNameState,
                onValueChange = { newFileNameState ->
                    fileNameState = newFileNameState
                    val newBase = newFileNameState.text.trim()
                    val newFullName = if (extension.isEmpty()) newBase else "$newBase.$extension"
                    onFileNameChange(newFullName)
                },
                isError = currentError != null,
                label = { Text(stringResource(R.string.download_rename_dialog_label)) },
                suffix = { if (extension.isNotEmpty()) Text(".$extension") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (isConfirmEnabled) onConfirm()
                    },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { focusState -> isFocused = focusState.isFocused },
            )

            if (qualityVariants.isNotEmpty() || isProbingQualities) {
                Spacer(modifier = Modifier.height(14.dp))
                StreamVariantsSegmentedSection(
                    videoVariants = videoVariants,
                    audioVariants = audioVariants,
                    selectedTabIndex = selectedTabIndex,
                    isProbingQualities = isProbingQualities,
                    selectedVariantId = selectedVariantId,
                    onTabSelected = { tabIdx ->
                        selectedTabIndex = tabIdx
                        val list = if (tabIdx == 1) audioVariants else videoVariants
                        list.firstOrNull()?.let { onSelectVariant?.invoke(it) }
                    },
                    onSelectVariant = { picked ->
                        onSelectVariant?.invoke(picked)
                    },
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = stringResource(R.string.download_save_in_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .clickable { onDirectorySelect() }
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = uhIconPainter(id = UhIconId.UH_IC_FOLDER_24),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = friendlyPath,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.download_change_folder),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onRememberChange(!dialogState.rememberAsDefault) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = dialogState.rememberAsDefault,
                    onCheckedChange = onRememberChange,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.download_remember_folder_checkbox),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.download_rename_dialog_cancel_button))
            }

            Spacer(modifier = Modifier.width(8.dp))

            Button(onClick = onConfirm, enabled = isConfirmEnabled) {
                Text(stringResource(R.string.download_rename_dialog_confirm_button))
            }
        }
    }
}

// --- Section: SegmentedVideoAndAudioVariants ---

@Composable
private fun StreamVariantsSegmentedSection(
    videoVariants: List<UhStreamQualityVariant>,
    audioVariants: List<UhStreamQualityVariant>,
    selectedTabIndex: Int,
    isProbingQualities: Boolean,
    selectedVariantId: String,
    onTabSelected: (Int) -> Unit,
    onSelectVariant: (UhStreamQualityVariant) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "Download Format",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (isProbingQualities) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                Text(
                    text = "Finding qualities…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(8.dp))

    // Segmented Video | Audio switcher
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SegmentedTypeTab(
            label = "Video (${videoVariants.size})",
            selected = selectedTabIndex == 0,
            enabled = videoVariants.isNotEmpty(),
            modifier = Modifier.weight(1f),
            onClick = { onTabSelected(0) },
        )
        SegmentedTypeTab(
            label = "Audio (${audioVariants.size})",
            selected = selectedTabIndex == 1,
            enabled = audioVariants.isNotEmpty(),
            modifier = Modifier.weight(1f),
            onClick = { onTabSelected(1) },
        )
    }

    Spacer(modifier = Modifier.height(8.dp))

    val activeList = if (selectedTabIndex == 1 && audioVariants.isNotEmpty()) audioVariants else videoVariants
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        activeList.forEach { variant ->
            val isSelected = variant.id == selectedVariantId ||
                (selectedVariantId.isBlank() && variant == activeList.firstOrNull())
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isSelected) MaterialTheme.colorScheme.surfaceContainerHighest
                else MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline.copy(alpha = 0.24f),
                        shape = RoundedCornerShape(12.dp),
                    )
                    .clickable { onSelectVariant(variant) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = isSelected,
                        onClick = { onSelectVariant(variant) },
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = variant.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val detailMeta = buildVariantMetaText(variant)
                        if (detailMeta.isNotEmpty()) {
                            Text(
                                text = detailMeta,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    VariantFormatBadge(text = variant.formatBadge)
                }
            }
        }
    }
}

@Composable
private fun SegmentedTypeTab(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = when {
                selected -> MaterialTheme.colorScheme.surface
                enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
            },
        )
    }
}

@Composable
private fun VariantFormatBadge(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text.uppercase(Locale.ROOT),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun buildVariantMetaText(v: UhStreamQualityVariant): String = buildList {
    when (v.kind) {
        "hls" -> add(if (v.pairedAudioUrl.isNotBlank()) "HLS + Audio → MP4" else "HLS → MP4")
        "dash" -> add(if (v.dashAudioRepId.isNotBlank() || v.pairedAudioUrl.isNotBlank()) "DASH + Audio → MP4" else "DASH → MP4")
        "audio_extract" -> add("Audio Extract → M4A")
        "audio" -> add("Direct Audio")
        else -> add("Direct Video")
    }
    if (v.contentLength > 0L) {
        val mb = v.contentLength / (1024.0 * 1024.0)
        add(if (mb >= 1.0) String.format(Locale.US, "%.1f MB", mb) else "${(v.contentLength / 1024L).coerceAtLeast(1L)} KB")
    } else if (v.bandwidthBps > 0L) {
        val mbps = v.bandwidthBps / 1_000_000.0
        add(if (mbps >= 1.0) String.format(Locale.US, "%.1f Mbps", mbps) else "${v.bandwidthBps / 1000L} kbps")
    }
}.joinToString(" • ")

internal fun enableConfirmButton(fileName: String): Boolean {
    val isInvalidRename = fileName.isEmpty() || '/' in fileName || '\u0000' in fileName
    if (isInvalidRename) return false
    val base = File(fileName).nameWithoutExtension
    return base.isNotBlank()
}

data class RenameAndChangeLocationDialogState(
    val fileName: String = "",
    val directoryPath: String = "",
    val rememberAsDefault: Boolean = false,
)

package com.titipong.verapocket.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.titipong.verapocket.BuildConfig
import com.titipong.verapocket.crypto.VeraCryptCipher
import com.titipong.verapocket.crypto.VeraCryptHash
import com.titipong.verapocket.fs.FatHealthReport
import com.titipong.verapocket.fs.VaultFileEntry
import com.titipong.verapocket.guard.VolumeShieldStatus
import com.titipong.verapocket.provider.VaultExternalFileProvider
import com.titipong.verapocket.service.RecentContainerItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private class CreateDocumentWithMimeContract : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>): Intent {
        val (fileName, mimeType) = input
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        return if (resultCode == android.app.Activity.RESULT_OK) intent?.data else null
    }
}

@Composable
fun VeraPocketApp(
    state: VaultUiState,
    viewModel: VaultViewModel
) {
    val openContainerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.prepareUnlockUri(uri)
    }

    val exportFileLauncher = rememberLauncherForActivityResult(
        contract = CreateDocumentWithMimeContract()
    ) { uri ->
        viewModel.completeExportEntry(uri)
    }

    val batchExportTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        viewModel.completeBatchExport(uri)
    }

    val systemDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onSystemDeleteResult(result.resultCode == android.app.Activity.RESULT_OK)
    }

    LaunchedEffect(state.pendingExportEntry) {
        val entry = state.pendingExportEntry
        if (entry != null) {
            val mime = VaultExternalFileProvider.exportSafeMimeType(entry.name)
            exportFileLauncher.launch(entry.name to mime)
        }
    }

    LaunchedEffect(state.pendingBatchExportPaths) {
        if (state.pendingBatchExportPaths.isNotEmpty()) {
            batchExportTreeLauncher.launch(null)
        }
    }

    LaunchedEffect(state.pendingSystemDeleteIntentSender) {
        val sender = state.pendingSystemDeleteIntentSender
        if (sender != null) {
            viewModel.consumePendingSystemDeleteIntentSender()
            systemDeleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (state.isVaultUnlocked) {
            VaultExplorerScreen(
                state = state,
                viewModel = viewModel
            )
        } else {
            VaultHubScreen(
                state = state,
                onPickContainer = { openContainerLauncher.launch(arrayOf("*/*")) },
                viewModel = viewModel
            )
        }

        if (state.isBusy) {
            BusyOverlay(
                message = state.busyMessage,
                progress = state.createProgress,
                canCancel = state.canCancelBusy,
                onCancel = viewModel::cancelActiveUnlock
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultHubScreen(
    state: VaultUiState,
    onPickContainer: () -> Unit,
    viewModel: VaultViewModel
) {
    var showCreateDialog by rememberSaveable { mutableStateOf(false) }
    var guardInfoExpanded by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "VeraPocket",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.width(8.dp))
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = "v${BuildConfig.VERSION_NAME}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = "Offline VeraCrypt Vault • Anti-Corruption Guard",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.statusBanner != null || state.errorMessage != null) {
                item {
                    MessageBanners(
                        statusBanner = state.statusBanner,
                        errorMessage = state.errorMessage,
                        onDismiss = viewModel::clearMessages
                    )
                }
            }

            item {
                Card(
                    onClick = { guardInfoExpanded = !guardInfoExpanded },
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Default.HealthAndSafety,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "ระบบกัน Container พัง 5 ชั้น",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (guardInfoExpanded) "Active Guard • แตะเพื่อซ่อน" else "Active Guard • แตะเพื่อดูรายละเอียด",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = if (guardInfoExpanded) {
                                    Icons.Default.KeyboardArrowUp
                                } else {
                                    Icons.Default.KeyboardArrowDown
                                },
                                contentDescription = if (guardInfoExpanded) "ซ่อนรายละเอียด" else "ขยายรายละเอียด",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        AnimatedVisibility(visible = guardInfoExpanded) {
                            Column {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "• Read-Only Shield เป็นค่าเริ่มต้น ป้องกันการเผลอเขียนทับ\n" +
                                        "• Pre-Image Write-Ahead Journal (.vpjournal) กู้คืนเซกเตอร์อัตโนมัติหากแบตหมดหรือสาย USB หลุด\n" +
                                        "• สลับใช้ Embedded Backup Header อัตโนมัติหากหัวไฟล์เสียหาย + ซิงก์ตาราง FAT1/FAT2 คู่ขนาน\n" +
                                        "• ทำงานออฟไลน์ 100% (ไม่มีสิทธิ์ INTERNET) และไม่เขียนไฟล์ชั่วคราวลงเครื่อง",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onPickContainer,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 50.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "เปิด VeraCrypt",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = { showCreateDialog = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 50.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "สร้างใหม่",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (state.recentContainers.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.History,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "คอนเทนเนอร์ล่าสุด",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                items(state.recentContainers, key = { it.uriString }) { item ->
                    RecentContainerCard(
                        item = item,
                        onSelect = { viewModel.prepareUnlockUri(Uri.parse(item.uriString)) },
                        onRollback = { viewModel.rollbackContainerFromHome(item) },
                        onRemove = { viewModel.removeRecent(item.uriString) }
                    )
                }
            }

            item {
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            text = "ตั้งค่าความปลอดภัยขณะใช้งาน",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("ป้องกันการแคปหน้าจอ (FLAG_SECURE)", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "ซ่อนเนื้อหาใน Recent Apps และบล็อกการอัดหน้าจอ",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.flagSecureEnabled,
                                onCheckedChange = viewModel::setFlagSecure
                            )
                        }
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("ล็อกอัตโนมัติเมื่อหน้าจอดับ / ถอด USB OTG", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "สั่ง fsync และล้างกุญแจ XTS ใน RAM ทันที",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.autoLockScreenOff,
                                onCheckedChange = viewModel::setAutoLockOnScreenOff
                            )
                        }
                        run {
                            val localCtx = androidx.compose.ui.platform.LocalContext.current
                            val notifGranted = state.notificationPermissionGranted
                            val notifPermLauncher = rememberLauncherForActivityResult(
                                contract = ActivityResultContracts.RequestPermission()
                            ) { granted ->
                                viewModel.refreshNotificationPermission()
                                if (!granted || !com.titipong.verapocket.service.VaultGuardService.isNotificationFullyEnabled(localCtx)) {
                                    openAppNotificationSettings(localCtx)
                                }
                            }
                            HorizontalDivider(Modifier.padding(vertical = 8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("แจ้งเตือนพร้อมปุ่มกดล็อกทันที", style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        if (notifGranted) {
                                            "พร้อมใช้งาน — ลากแถบแจ้งเตือนลงมากดล็อกได้ทุกเมื่อ"
                                        } else {
                                            "กรุณาเปิดสิทธิ์การแจ้งเตือนเพื่อให้ปุ่มล็อกด่วนแสดงบนแถบสถานะ"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (notifGranted) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        }
                                    )
                                }
                                if (!notifGranted) {
                                    OutlinedButton(
                                        onClick = {
                                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                                notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                            } else {
                                                openAppNotificationSettings(localCtx)
                                            }
                                        }
                                    ) {
                                        Text("อนุญาต")
                                    }
                                } else {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "VeraPocket v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "By NorthXbar",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }

    if (state.selectedUnlockUri != null && !state.isBusy) {
        UnlockContainerDialog(
            containerUri = state.selectedUnlockUri,
            containerName = state.selectedUnlockName,
            onDismiss = viewModel::cancelUnlockSelection,
            onConfirmUnlock = { pw, pim, kfUris, hash, cipher, ro, backup, hidden, protPw ->
                viewModel.unlockContainer(
                    uri = state.selectedUnlockUri,
                    passwordChars = pw,
                    pim = pim,
                    keyfileUris = kfUris,
                    preferredHash = hash,
                    preferredCipher = cipher,
                    readOnlyShield = ro,
                    forceBackupHeader = backup,
                    openHiddenVolume = hidden,
                    protectHiddenPasswordChars = protPw
                )
            }
        )
    }

    if (showCreateDialog) {
        CreateContainerDialog(
            onDismiss = { showCreateDialog = false },
            onCreateConfirmed = { uri, sizeMb, pw, cipher, hash, pim, label ->
                showCreateDialog = false
                viewModel.createNewContainer(uri, sizeMb, pw, cipher, hash, pim, label)
            }
        )
    }
}

@Composable
private fun RecentContainerCard(
    item: RecentContainerItem,
    onSelect: () -> Unit,
    onRollback: () -> Unit,
    onRemove: () -> Unit
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "เปิดล่าสุด: ${formatTimestamp(item.lastOpenedEpochMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRemove) {
                    Icon(Icons.Default.Close, contentDescription = "ลบจากรายการล่าสุด")
                }
            }

            if (item.pendingJournal != null) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "พบ Journal กู้คืน (${item.pendingJournal.sectorCount} เซกเตอร์)",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "ธุรกรรม '${item.pendingJournal.operationName}' ถูกตัดจังหวะ",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        Button(
                            onClick = onRollback,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Rollback")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnlockContainerDialog(
    containerUri: Uri,
    containerName: String,
    onDismiss: () -> Unit,
    onConfirmUnlock: (
        passwordChars: CharArray,
        pim: Int,
        keyfiles: List<Uri>,
        hash: VeraCryptHash?,
        cipher: VeraCryptCipher?,
        readOnlyShield: Boolean,
        forceBackupHeader: Boolean,
        openHiddenVolume: Boolean,
        protectHiddenPassword: CharArray?
    ) -> Unit
) {
    var password by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var readOnlyShield by rememberSaveable { mutableStateOf(true) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var pimText by rememberSaveable { mutableStateOf("") }
    var selectedHashName by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCipherName by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedHash = selectedHashName?.let { runCatching { VeraCryptHash.valueOf(it) }.getOrNull() }
    val selectedCipher = selectedCipherName?.let { runCatching { VeraCryptCipher.valueOf(it) }.getOrNull() }
    var forceBackupHeader by rememberSaveable { mutableStateOf(false) }
    var openHidden by rememberSaveable { mutableStateOf(false) }
    var protectHiddenPw by rememberSaveable { mutableStateOf("") }
    val keyfileUris = remember { mutableStateListOf<Uri>() }

    val keyfilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        keyfileUris.addAll(uris.filterNot { it in keyfileUris })
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("ปลดล็อกคอนเทนเนอร์", fontWeight = FontWeight.Bold)
                Text(
                    text = containerName.ifBlank { containerUri.lastPathSegment ?: "vault.hc" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("รหัสผ่าน (Password)") },
                    singleLine = true,
                    visualTransformation = if (showPassword) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrect = false
                    ),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Read-Only Shield (แนะนำ)",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                "ป้องกันการเขียนทับ 100% (สลับโหมดเขียนทีหลังได้)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        Switch(
                            checked = readOnlyShield,
                            onCheckedChange = { readOnlyShield = it }
                        )
                    }
                }

                TextButton(onClick = { showAdvanced = !showAdvanced }) {
                    Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (showAdvanced) "ซ่อนตัวเลือกขั้นสูง (PIM / Keyfiles / Hash)" else "ตัวเลือกขั้นสูง (PIM / Keyfiles / Backup Header)")
                }

                AnimatedVisibility(visible = showAdvanced) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("PRF / KDF (Auto = ตรวจสอบอัตโนมัติทุกตัว):", style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = selectedHash == null,
                                onClick = { selectedHashName = null },
                                label = { Text("Auto") }
                            )
                            VeraCryptHash.entries.forEach { h ->
                                FilterChip(
                                    selected = selectedHash == h,
                                    onClick = { selectedHashName = h.name },
                                    label = { Text(h.displayName) }
                                )
                            }
                        }

                        Text("Cipher Algorithm (Auto = ตรวจทั้งเดี่ยวและ Cascade):", style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = selectedCipher == null,
                                onClick = { selectedCipherName = null },
                                label = { Text("Auto") }
                            )
                            VeraCryptCipher.entries.forEach { c ->
                                FilterChip(
                                    selected = selectedCipher == c,
                                    onClick = { selectedCipherName = c.name },
                                    label = { Text(c.displayName) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = pimText,
                            onValueChange = { pimText = it.filter(Char::isDigit) },
                            label = { Text("PIM (เว้นว่าง = มาตรฐาน 500,000 รอบ)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedButton(
                            onClick = { keyfilePicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Key, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (keyfileUris.isEmpty()) {
                                    "เลือก Keyfile(s)"
                                } else {
                                    "เลือกแล้ว ${keyfileUris.size} Keyfile(s)"
                                }
                            )
                        }
                        if (keyfileUris.isNotEmpty()) {
                            TextButton(onClick = { keyfileUris.clear() }) {
                                Text("ล้างรายการ Keyfiles")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("เปิดด้วย Embedded Backup Header", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = forceBackupHeader, onCheckedChange = { forceBackupHeader = it })
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("เปิด Hidden Volume (โวลุ่มซ่อน)", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = openHidden, onCheckedChange = { openHidden = it })
                        }

                        if (!openHidden && !readOnlyShield) {
                            OutlinedTextField(
                                value = protectHiddenPw,
                                onValueChange = { protectHiddenPw = it },
                                label = { Text("รหัสป้องกันการเขียนทับ Hidden Volume (ถ้ามี)") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val pwChars = password.toCharArray()
                    val protChars = protectHiddenPw.takeIf { it.isNotEmpty() }?.toCharArray()
                    password = ""
                    protectHiddenPw = ""
                    onConfirmUnlock(
                        pwChars,
                        pimText.toIntOrNull() ?: 0,
                        keyfileUris.toList(),
                        selectedHash,
                        selectedCipher,
                        readOnlyShield,
                        forceBackupHeader,
                        openHidden,
                        protChars
                    )
                },
                enabled = password.isNotEmpty() || keyfileUris.isNotEmpty()
            ) {
                Icon(Icons.Default.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("ปลดล็อก")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("ยกเลิก")
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateContainerDialog(
    onDismiss: () -> Unit,
    onCreateConfirmed: (
        targetUri: Uri,
        sizeMb: Int,
        passwordChars: CharArray,
        cipher: VeraCryptCipher,
        hash: VeraCryptHash,
        pim: Int,
        label: String
    ) -> Unit
) {
    var fileName by rememberSaveable { mutableStateOf("my_vault.hc") }
    var sizeText by rememberSaveable { mutableStateOf("16") }
    var sizeUnitIsGb by rememberSaveable { mutableStateOf(false) }
    var cipherName by rememberSaveable { mutableStateOf(VeraCryptCipher.AES_256.name) }
    var hashName by rememberSaveable { mutableStateOf(VeraCryptHash.SHA_512.name) }
    val cipher = VeraCryptCipher.valueOf(cipherName)
    val hash = VeraCryptHash.valueOf(hashName)
    var pimText by rememberSaveable { mutableStateOf("") }
    var volumeLabel by rememberSaveable { mutableStateOf("VERAPOCKET") }
    var password by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }

    val parsedValue = sizeText.trim().toIntOrNull()
    val computedSizeMb: Int? = when {
        parsedValue == null || parsedValue <= 0 -> null
        sizeUnitIsGb -> {
            val mb = parsedValue.toLong() * 1024L
            if (mb in 1L..32768L) mb.toInt() else null
        }
        else -> if (parsedValue in 1..32768) parsedValue else null
    }
    val sizeError: String? = when {
        sizeText.isBlank() -> "กรุณาระบุขนาดคอนเทนเนอร์"
        parsedValue == null || parsedValue <= 0 -> "กรุณากรอกตัวเลขที่มากกว่า 0"
        computedSizeMb == null -> "รองรับขนาดตั้งแต่ 1 MB ถึง 32 GB (32,768 MB)"
        else -> null
    }

    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val finalMb = computedSizeMb
        if (uri != null && finalMb != null) {
            val pwChars = password.toCharArray()
            password = ""
            confirmPassword = ""
            onCreateConfirmed(
                uri,
                finalMb,
                pwChars,
                cipher,
                hash,
                pimText.toIntOrNull() ?: 0,
                volumeLabel
            )
        }
    }

    val passwordsValid = password.length >= 4 && password == confirmPassword
    val formValid = passwordsValid && computedSizeMb != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("สร้างคอนเทนเนอร์ VeraCrypt (.hc)", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    label = { Text("ชื่อไฟล์คอนเทนเนอร์") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("ขนาดคอนเทนเนอร์:", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val presets = listOf(
                        Triple(4, false, "4 MB"),
                        Triple(16, false, "16 MB"),
                        Triple(64, false, "64 MB"),
                        Triple(128, false, "128 MB"),
                        Triple(256, false, "256 MB"),
                        Triple(512, false, "512 MB"),
                        Triple(1, true, "1 GB")
                    )
                    presets.forEach { (value, isGb, label) ->
                        val presetMb = if (isGb) value * 1024 else value
                        FilterChip(
                            selected = computedSizeMb == presetMb,
                            onClick = {
                                sizeUnitIsGb = isGb
                                sizeText = value.toString()
                            },
                            label = { Text(label) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = sizeText,
                        onValueChange = { input ->
                            sizeText = input.filter(Char::isDigit).take(5)
                        },
                        label = { Text("กำหนดขนาดเอง") },
                        singleLine = true,
                        isError = sizeError != null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = !sizeUnitIsGb,
                        onClick = {
                            if (sizeUnitIsGb) {
                                val currentGb = sizeText.toIntOrNull()
                                sizeUnitIsGb = false
                                if (currentGb != null && currentGb in 1..32) {
                                    sizeText = (currentGb * 1024).toString()
                                }
                            }
                        },
                        label = { Text("MB", maxLines = 1, softWrap = false) }
                    )
                    FilterChip(
                        selected = sizeUnitIsGb,
                        onClick = {
                            if (!sizeUnitIsGb) {
                                val currentMb = sizeText.toIntOrNull()
                                sizeUnitIsGb = true
                                sizeText = if (currentMb != null && currentMb >= 1024) {
                                    (currentMb / 1024).coerceIn(1, 32).toString()
                                } else {
                                    "1"
                                }
                            }
                        },
                        label = { Text("GB", maxLines = 1, softWrap = false) }
                    )
                }
                if (sizeError != null) {
                    Text(
                        text = sizeError,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (computedSizeMb != null) {
                    val summary = if (computedSizeMb >= 1024) {
                        val gb = computedSizeMb / 1024.0
                        String.format(Locale.US, "ขนาดที่จะสร้าง: %,d MB (%.2f GB)", computedSizeMb, gb)
                    } else {
                        "ขนาดที่จะสร้าง: $computedSizeMb MB"
                    }
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Text("อัลกอริทึมเข้ารหัส (XTS Mode):", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VeraCryptCipher.singleCiphers.forEach { c ->
                        FilterChip(
                            selected = cipher == c,
                            onClick = { cipherName = c.name },
                            label = { Text(c.displayName) }
                        )
                    }
                }

                Text("อัลกอริทึม Hash (PBKDF2):", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VeraCryptHash.pbkdf2Hashes.forEach { h ->
                        FilterChip(
                            selected = hash == h,
                            onClick = { hashName = h.name },
                            label = { Text(h.displayName) }
                        )
                    }
                }

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("ตั้งรหัสผ่าน (อย่างน้อย 4 ตัวอักษร)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = { Text("ยืนยันรหัสผ่านอีกครั้ง") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    isError = confirmPassword.isNotEmpty() && password != confirmPassword,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = pimText,
                    onValueChange = { pimText = it.filter(Char::isDigit) },
                    label = { Text("PIM (เว้นว่าง = 500,000 รอบมาตรฐาน)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanName = if (fileName.endsWith(".hc") || fileName.endsWith(".vc")) {
                        fileName
                    } else {
                        "$fileName.hc"
                    }
                    saveLauncher.launch(cleanName)
                },
                enabled = formValid
            ) {
                Text("เลือกที่จัดเก็บและสร้าง")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("ยกเลิก") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultExplorerScreen(
    state: VaultUiState,
    viewModel: VaultViewModel
) {
    val context = LocalContext.current
    var pendingExternalOpenEntry by remember { mutableStateOf<VaultFileEntry?>(null) }
    val openExternally: (VaultFileEntry) -> Unit = { entry ->
        pendingExternalOpenEntry = entry
    }

    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showNewNoteDialog by remember { mutableStateOf(false) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var pendingSingleDeleteEntry by remember { mutableStateOf<VaultFileEntry?>(null) }
    var pendingRenameEntry by remember { mutableStateOf<VaultFileEntry?>(null) }
    var pendingDetailsEntry by remember { mutableStateOf<VaultFileEntry?>(null) }
    var showMoveDialog by remember { mutableStateOf(false) }
    var pendingExportEntries by remember { mutableStateOf<List<VaultFileEntry>>(emptyList()) }
    var showExportTargetDialog by remember { mutableStateOf(false) }
    var showInAppMediaPicker by remember { mutableStateOf(false) }
    var showInAppFileBrowser by remember { mutableStateOf(false) }
    var showInAppExportFolderPicker by remember { mutableStateOf(false) }
    var fabExpanded by remember { mutableStateOf(false) }

    val startExportFlow: (List<VaultFileEntry>) -> Unit = { entries ->
        if (entries.isNotEmpty()) {
            pendingExportEntries = entries
            showExportTargetDialog = true
        }
    }

    var isSearchVisible by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchAllFolders by remember { mutableStateOf(false) }
    var globalSearchResults by remember { mutableStateOf<List<VaultFileEntry>>(emptyList()) }
    val searchFocusRequester = remember { FocusRequester() }

    LaunchedEffect(isSearchVisible) {
        if (isSearchVisible) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(isSearchVisible, searchAllFolders, searchQuery, state.directoryEntries) {
        if (isSearchVisible && searchAllFolders && searchQuery.isNotBlank()) {
            globalSearchResults = viewModel.searchEntriesInVault(searchQuery)
        } else {
            globalSearchResults = emptyList()
        }
    }

    // Optional fallback SAF picker (only used if user explicitly taps fallback in the built-in file browser)
    val importFilesFallbackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importExternalFiles(uris)
    }

    val isReadOnly = state.shieldStatus?.isReadOnlyShieldActive ?: true
    val isSelectionMode = state.selectedPaths.isNotEmpty()
    val trimmedQuery = searchQuery.trim()
    val usingGlobalSearch = isSearchVisible && searchAllFolders && trimmedQuery.isNotEmpty()
    val filteredEntries = remember(
        state.directoryEntries,
        state.activeMediaFilter,
        isSearchVisible,
        trimmedQuery,
        usingGlobalSearch,
        globalSearchResults
    ) {
        val base = if (usingGlobalSearch) globalSearchResults else state.directoryEntries
        base.filter { entry ->
            MediaFileClassifier.matchesFilter(entry, state.activeMediaFilter) &&
                (!isSearchVisible || trimmedQuery.isEmpty() || entry.name.contains(trimmedQuery, ignoreCase = true))
        }
    }
    val allVisibleSelected = remember(filteredEntries, state.selectedPaths) {
        filteredEntries.isNotEmpty() && filteredEntries.all { it.path in state.selectedPaths }
    }
    val imageCount = remember(state.directoryEntries) {
        state.directoryEntries.count { !it.isDirectory && MediaFileClassifier.isImage(it.name) }
    }
    val videoCount = remember(state.directoryEntries) {
        state.directoryEntries.count { !it.isDirectory && MediaFileClassifier.isVideo(it.name) }
    }
    val siblingImages = remember(filteredEntries) {
        filteredEntries.filter { !it.isDirectory && MediaFileClassifier.isImage(it.name) }
    }
    val siblingVideos = remember(filteredEntries) {
        filteredEntries.filter { !it.isDirectory && MediaFileClassifier.isVideo(it.name) }
    }

    BackHandler(enabled = isSelectionMode && state.previewContent == null) {
        viewModel.clearSelection()
    }

    BackHandler(enabled = !isSelectionMode && isSearchVisible && state.previewContent == null) {
        isSearchVisible = false
        searchQuery = ""
        searchAllFolders = false
    }

    BackHandler(enabled = !isSelectionMode && !isSearchVisible && state.currentPath != "/" && state.previewContent == null) {
        viewModel.navigateUp()
    }

    Scaffold(
        topBar = {
            if (isSelectionMode) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        actionIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    navigationIcon = {
                        IconButton(onClick = viewModel::clearSelection) {
                            Icon(Icons.Default.Close, contentDescription = "ยกเลิกการเลือก")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = "เลือกแล้ว ${state.selectedPaths.size} รายการ",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            if (isReadOnly) {
                                Text(
                                    text = "โหมด Read-Only • ส่งออกได้อย่างเดียว",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { viewModel.selectAllVisible(filteredEntries.map { it.path }) }
                        ) {
                            Icon(
                                imageVector = if (allVisibleSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                                contentDescription = if (allVisibleSelected) "ยกเลิกเลือกทั้งหมด" else "เลือกทั้งหมด"
                            )
                        }
                    }
                )
            } else if (isSearchVisible) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                isSearchVisible = false
                                searchQuery = ""
                                searchAllFolders = false
                            }
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "ปิดค้นหา")
                        }
                    },
                    title = {
                        TextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = {
                                Text(
                                    text = if (searchAllFolders) "ค้นหาทั้งตู้..." else "ค้นหาชื่อไฟล์หรือโฟลเดอร์...",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocusRequester)
                        )
                    },
                    actions = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "ล้างคำค้นหา")
                            }
                        }
                    }
                )
            } else {
                TopAppBar(
                    title = {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = state.activeVaultName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${state.shieldStatus?.cipher?.displayName ?: ""} • ${state.shieldStatus?.hash?.displayName ?: ""}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                onClick = { viewModel.toggleReadOnlyShield(!isReadOnly) },
                                shape = RoundedCornerShape(14.dp),
                                color = if (isReadOnly) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.tertiaryContainer
                                },
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isReadOnly) {
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                                    } else {
                                        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)
                                    }
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isReadOnly) Icons.Default.Shield else Icons.Default.Edit,
                                        contentDescription = null,
                                        tint = if (isReadOnly) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onTertiaryContainer
                                        },
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = if (isReadOnly) "Read-Only" else "Safe Write",
                                        fontSize = 11.sp,
                                        lineHeight = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isReadOnly) {
                                            MaterialTheme.colorScheme.onSecondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onTertiaryContainer
                                        },
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            Spacer(Modifier.width(2.dp))
                            IconButton(
                                onClick = { isSearchVisible = true },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = "ค้นหาไฟล์",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                            IconButton(
                                onClick = viewModel::openHealthInspector,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.HealthAndSafety,
                                    contentDescription = "ตรวจสอบสุขภาพคอนเทนเนอร์",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                            IconButton(
                                onClick = viewModel::lockVault,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = "ล็อกโวลุ่มทันที",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                        }
                    }
                )
            }
        },
        bottomBar = {
            if (isSelectionMode) {
                Surface(
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                val allKnown = (state.directoryEntries + globalSearchResults).associateBy { it.path }
                                val chosen = state.selectedPaths.mapNotNull { allKnown[it] }
                                startExportFlow(chosen)
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("ส่งออก", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = { showMoveDialog = true },
                            enabled = !isReadOnly,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.DriveFileMove,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("ย้าย", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = { showBatchDeleteConfirm = true },
                            enabled = !isReadOnly,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)
                        ) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("ลบ", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            if (!isReadOnly && !isSelectionMode) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AnimatedVisibility(visible = fabExpanded) {
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SmallFloatingActionButton(
                                onClick = {
                                    fabExpanded = false
                                    showInAppMediaPicker = true
                                }
                            ) {
                                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.PermMedia, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("นำเข้ารูป / วิดีโอ")
                                }
                            }
                            SmallFloatingActionButton(
                                onClick = {
                                    fabExpanded = false
                                    showInAppFileBrowser = true
                                }
                            ) {
                                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.UploadFile, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("นำเข้าไฟล์อื่นๆ")
                                }
                            }
                            SmallFloatingActionButton(
                                onClick = {
                                    fabExpanded = false
                                    showNewNoteDialog = true
                                }
                            ) {
                                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("สร้างไฟล์ข้อความ")
                                }
                            }
                            SmallFloatingActionButton(
                                onClick = {
                                    fabExpanded = false
                                    showNewFolderDialog = true
                                }
                            ) {
                                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CreateNewFolder, contentDescription = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("โฟลเดอร์ใหม่")
                                }
                            }
                        }
                    }

                    FloatingActionButton(onClick = { fabExpanded = !fabExpanded }) {
                        Icon(
                            if (fabExpanded) Icons.Default.Close else Icons.Default.Add,
                            contentDescription = "เพิ่มรายการ"
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (state.statusBanner != null || state.errorMessage != null) {
                MessageBanners(
                    statusBanner = state.statusBanner,
                    errorMessage = state.errorMessage,
                    onDismiss = viewModel::clearMessages,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                )
            }

            val pendingJournal = state.shieldStatus?.pendingJournal
            if (pendingJournal != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    shape = MaterialTheme.shapes.small
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "พบธุรกรรมเขียนค้าง (${pendingJournal.operationName}) กรุณา Rollback ก่อนเขียนต่อ",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = viewModel::rollbackActiveVolumeJournal) {
                            Text("Rollback")
                        }
                    }
                }
            }

            if (!state.notificationPermissionGranted) {
                val localCtx = androidx.compose.ui.platform.LocalContext.current
                val unlockedNotifLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    viewModel.refreshNotificationPermission()
                    if (!granted || !com.titipong.verapocket.service.VaultGuardService.isNotificationFullyEnabled(localCtx)) {
                        openAppNotificationSettings(localCtx)
                    }
                }
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    shape = MaterialTheme.shapes.small
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "ยังไม่เปิดสิทธิ์แจ้งเตือน — ปุ่มล็อกด่วนบนแถบสถานะจึงยังไม่แสดง",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                    unlockedNotifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    openAppNotificationSettings(localCtx)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("เปิดแจ้งเตือน", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            // Slim Breadcrumb bar
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Root (/)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { viewModel.navigateToDirectory("/") }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                    val segments = state.currentPath.trim('/').split('/').filter { it.isNotEmpty() }
                    var running = ""
                    for (seg in segments) {
                        running += "/$seg"
                        val target = running
                        Text(
                            text = "/",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 2.dp)
                        )
                        Text(
                            text = seg,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { viewModel.navigateToDirectory(target) }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // In-app Media Filter bar (All / Photos / Videos / Other + All-Folders search toggle)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 0.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isSearchVisible) {
                    FilterChip(
                        selected = searchAllFolders,
                        onClick = { searchAllFolders = !searchAllFolders },
                        label = { Text("ทุกโฟลเดอร์") },
                        leadingIcon = {
                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    )
                }
                MediaFilter.entries.forEach { filter ->
                    val label = when (filter) {
                        MediaFilter.IMAGES -> "${filter.label} ($imageCount)"
                        MediaFilter.VIDEOS -> "${filter.label} ($videoCount)"
                        else -> filter.label
                    }
                    FilterChip(
                        selected = state.activeMediaFilter == filter,
                        onClick = { viewModel.setMediaFilter(filter) },
                        label = { Text(label) },
                        leadingIcon = when (filter) {
                            MediaFilter.IMAGES -> ({
                                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                            })
                            MediaFilter.VIDEOS -> ({
                                Icon(Icons.Default.VideoFile, contentDescription = null, modifier = Modifier.size(16.dp))
                            })
                            else -> null
                        }
                    )
                }
            }
            HorizontalDivider()

            if (filteredEntries.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Icon(
                            imageVector = if (isSearchVisible && trimmedQuery.isNotEmpty()) {
                                Icons.Default.Search
                            } else {
                                Icons.Default.FolderOpen
                            },
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = when {
                                isSearchVisible && trimmedQuery.isNotEmpty() ->
                                    "ไม่พบรายการที่ตรงกับ \"$trimmedQuery\""
                                state.directoryEntries.isNotEmpty() ->
                                    "ไม่พบรายการประเภท '${state.activeMediaFilter.label}' ในโฟลเดอร์นี้"
                                isReadOnly ->
                                    "โฟลเดอร์ว่างเปล่า (สลับเป็น Safe Write มุมขวาบนเพื่อเพิ่มรูป/วิดีโอ)"
                                else ->
                                    "โฟลเดอร์ว่างเปล่า กดปุ่ม + เพื่อนำเข้ารูปภาพ วิดีโอ หรือสร้างโน้ตลับ"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredEntries, key = { it.path }) { entry ->
                        val isSelected = entry.path in state.selectedPaths
                        VaultEntryRow(
                            entry = entry,
                            canModify = !isReadOnly,
                            isSelectionMode = isSelectionMode,
                            isSelected = isSelected,
                            showParentPath = usingGlobalSearch,
                            onOpen = {
                                if (isSelectionMode) {
                                    viewModel.toggleEntrySelection(entry.path)
                                } else {
                                    if (entry.isDirectory && usingGlobalSearch) {
                                        isSearchVisible = false
                                        searchQuery = ""
                                        searchAllFolders = false
                                    }
                                    viewModel.openEntryInMemory(entry)
                                }
                            },
                            onLongPress = { viewModel.startSelection(entry.path) },
                            onOpenExternal = { openExternally(entry) },
                            onExport = { startExportFlow(listOf(entry)) },
                            onRename = { pendingRenameEntry = entry },
                            onDetails = { pendingDetailsEntry = entry },
                            onDelete = { pendingSingleDeleteEntry = entry }
                        )
                    }
                }
            }
        }
    }

    if (showNewFolderDialog) {
        SimpleInputDialog(
            title = "สร้างโฟลเดอร์ใหม่",
            label = "ชื่อโฟลเดอร์ (รองรับภาษาไทย)",
            initialValue = "",
            onDismiss = { showNewFolderDialog = false },
            onConfirm = { name ->
                showNewFolderDialog = false
                viewModel.createFolder(name)
            }
        )
    }

    if (showNewNoteDialog) {
        NoteEditorDialog(
            initialFileName = "secret_note.txt",
            initialContent = "",
            isNewFile = true,
            canSave = true,
            onDismiss = { showNewNoteDialog = false },
            onSave = { name, body ->
                showNewNoteDialog = false
                viewModel.saveTextNote(name, body)
            }
        )
    }

    val preview = state.previewContent
    if (preview != null) {
        when (preview) {
            is InMemoryPreviewContent.TextDocument -> {
                NoteEditorDialog(
                    initialFileName = preview.entry.path,
                    initialContent = preview.text,
                    isNewFile = false,
                    canSave = !isReadOnly,
                    onDismiss = viewModel::closePreview,
                    onSave = { path, body -> viewModel.saveTextNote(path, body) }
                )
            }
            is InMemoryPreviewContent.ImagePreview -> {
                InAppImageViewerOverlay(
                    entry = preview.entry,
                    bitmap = preview.bitmap,
                    siblingMedia = siblingImages,
                    onOpenExternal = { active -> openExternally(active) },
                    onExport = { active -> startExportFlow(listOf(active)) },
                    onClose = viewModel::closePreview
                )
            }
            is InMemoryPreviewContent.VideoStream -> {
                InAppVideoPlayerOverlay(
                    entry = preview.entry,
                    reader = preview.reader,
                    siblingVideos = siblingVideos,
                    onNavigateTo = viewModel::openEntryInMemory,
                    onOpenExternal = { openExternally(preview.entry) },
                    onExport = { startExportFlow(listOf(preview.entry)) },
                    onClose = viewModel::closePreview
                )
            }
            is InMemoryPreviewContent.PdfStream -> {
                InAppPdfViewerOverlay(
                    entry = preview.entry,
                    reader = preview.reader,
                    onOpenExternal = { openExternally(preview.entry) },
                    onExport = { startExportFlow(listOf(preview.entry)) },
                    onClose = viewModel::closePreview
                )
            }
            is InMemoryPreviewContent.BinarySummary -> {
                AlertDialog(
                    onDismissRequest = viewModel::closePreview,
                    title = { Text(preview.entry.name) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("ขนาด: ${formatBytes(preview.entry.sizeBytes)}")
                            Text(
                                "SHA-256:\n${preview.sha256Hex}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                "ตัวอย่าง 64 ไบต์แรก (RAM):\n${preview.headHex}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace
                            )
                            Spacer(Modifier.height(4.dp))
                            OutlinedButton(
                                onClick = {
                                    val target = preview.entry
                                    viewModel.closePreview()
                                    startExportFlow(listOf(target))
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("ส่งออกไฟล์ (Export)")
                            }
                        }
                    },
                    confirmButton = {
                        Button(onClick = { openExternally(preview.entry) }) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("เปิดด้วยแอปอื่น")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::closePreview) { Text("ปิด") }
                    }
                )
            }
        }
    }

    val renameTarget = pendingRenameEntry
    if (renameTarget != null) {
        RenameEntryDialog(
            entry = renameTarget,
            onDismiss = { pendingRenameEntry = null },
            onConfirm = { newName ->
                pendingRenameEntry = null
                viewModel.renameEntry(renameTarget, newName)
            }
        )
    }

    val detailsTarget = pendingDetailsEntry
    if (detailsTarget != null) {
        FileDetailsDialog(
            entry = detailsTarget,
            canModify = !isReadOnly,
            loadDetails = { viewModel.inspectEntryDetails(detailsTarget) },
            computeSha256 = { viewModel.computeEntrySha256(detailsTarget) },
            onRename = {
                pendingDetailsEntry = null
                pendingRenameEntry = detailsTarget
            },
            onDismiss = { pendingDetailsEntry = null }
        )
    }

    val externalOpenTarget = pendingExternalOpenEntry
    if (externalOpenTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingExternalOpenEntry = null },
            title = { Text("คำเตือนความเป็นส่วนตัว", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "ต้องการเปิด '${externalOpenTarget.name}' ด้วยแอปภายนอกใช่หรือไม่?\n\n" +
                        "• VeraPocket จะสตรีมจาก RAM โดยไม่สร้างไฟล์ชั่วคราว และจะตัดสิทธิ์ทันทีเมื่อกดล็อก\n" +
                        "• อย่างไรก็ตาม แอปภายนอก (เช่น แอปเล่นวิดีโอหรือ PDF อื่น) อาจบันทึกประวัติชื่อไฟล์หรือภาพปกไว้ในแคชของแอปนั้นเอง\n\n" +
                        "แนะนำให้เปิดดูด้วยตัวเล่นในแอป VeraPocket เพื่อความเป็นส่วนตัวสูงสุด"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingExternalOpenEntry = null
                        viewModel.openEntryExternally(context, externalOpenTarget)
                    }
                ) {
                    Text("เปิดด้วยแอปภายนอก")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingExternalOpenEntry = null }) {
                    Text("ยกเลิก")
                }
            }
        )
    }

    val singleDeleteTarget = pendingSingleDeleteEntry
    if (singleDeleteTarget != null) {
        val confirmText = if (singleDeleteTarget.isDirectory) {
            "ต้องการลบโฟลเดอร์ '${singleDeleteTarget.name}' และไฟล์ทั้งหมดด้านในออกจากคอนเทนเนอร์ใช่หรือไม่?\n\nการลบนี้ไม่สามารถกู้คืนได้"
        } else {
            "ต้องการลบไฟล์ '${singleDeleteTarget.name}' ออกจากคอนเทนเนอร์ใช่หรือไม่?\n\nการลบนี้ไม่สามารถกู้คืนได้"
        }
        AlertDialog(
            onDismissRequest = { pendingSingleDeleteEntry = null },
            title = { Text("ยืนยันการลบ", fontWeight = FontWeight.Bold) },
            text = { Text(confirmText) },
            confirmButton = {
                Button(
                    onClick = {
                        pendingSingleDeleteEntry = null
                        viewModel.deleteEntry(singleDeleteTarget)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("ลบ")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSingleDeleteEntry = null }) { Text("ยกเลิก") }
            }
        )
    }

    if (showBatchDeleteConfirm && state.selectedPaths.isNotEmpty()) {
        val knownEntries = (state.directoryEntries + globalSearchResults).distinctBy { it.path }
        val selectedFolderCount = knownEntries.count {
            it.isDirectory && it.path in state.selectedPaths
        }
        val extraWarning = if (selectedFolderCount > 0) {
            "\n\nหมายเหตุ: มีโฟลเดอร์ $selectedFolderCount รายการ (ไฟล์ทั้งหมดด้านในจะถูกลบด้วย)"
        } else {
            ""
        }
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = { Text("ยืนยันการลบ ${state.selectedPaths.size} รายการ", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "ต้องการลบไฟล์/โฟลเดอร์ที่เลือกทั้งหมด ${state.selectedPaths.size} รายการออกจากคอนเทนเนอร์ใช่หรือไม่?$extraWarning"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showBatchDeleteConfirm = false
                        viewModel.deleteSelectedEntries()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("ลบทั้งหมด")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) { Text("ยกเลิก") }
            }
        )
    }

    if (showMoveDialog && state.selectedPaths.isNotEmpty()) {
        MoveDestinationDialog(
            sourceDirPath = state.currentPath,
            selectedPaths = state.selectedPaths,
            listSubdirectories = viewModel::listSubdirectoriesForPicker,
            onCreateFolder = viewModel::createFolderInPicker,
            onDismiss = { showMoveDialog = false },
            onConfirmMove = { destDir ->
                showMoveDialog = false
                viewModel.moveSelectedEntries(destDir)
            }
        )
    }

    if (showExportTargetDialog && pendingExportEntries.isNotEmpty()) {
        val exportTitle = if (pendingExportEntries.size == 1) {
            "ส่งออก '${pendingExportEntries[0].name}'"
        } else {
            "เลือกปลายทางส่งออก (${pendingExportEntries.size} รายการ)"
        }
        AlertDialog(
            onDismissRequest = {
                showExportTargetDialog = false
                pendingExportEntries = emptyList()
            },
            title = {
                Text(
                    text = exportTitle,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            val targets = pendingExportEntries
                            showExportTargetDialog = false
                            pendingExportEntries = emptyList()
                            viewModel.exportEntriesToDownloads(targets, "VeraPocket")
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Downloads/VeraPocket (แนะนำ)")
                    }
                    OutlinedButton(
                        onClick = {
                            val targets = pendingExportEntries
                            showExportTargetDialog = false
                            pendingExportEntries = emptyList()
                            viewModel.exportEntriesToDownloads(targets, null)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Downloads (โฟลเดอร์หลัก)")
                    }
                    OutlinedButton(
                        onClick = {
                            showExportTargetDialog = false
                            showInAppExportFolderPicker = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("เลือกโฟลเดอร์อื่นเอง...")
                    }
                    Text(
                        text = "ปุ่ม \"เลือกโฟลเดอร์อื่นเอง...\" จะเปิดระบบไฟล์ภายในแอปโดยตรง สามารถเลือกหรือสร้างโฟลเดอร์ใดก็ได้ในเครื่องและคงชื่อไฟล์เดิมครบถ้วน",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = {
                        showExportTargetDialog = false
                        pendingExportEntries = emptyList()
                    }
                ) { Text("ยกเลิก") }
            }
        )
    }

    if (state.postExportDeletePromptPaths.isNotEmpty()) {
        val count = state.postExportDeletePromptPaths.size
        AlertDialog(
            onDismissRequest = viewModel::dismissPostExportDeletePrompt,
            title = { Text("ส่งออกสำเร็จแล้ว", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "${state.postExportSummary}\n\nต้องการลบไฟล์ต้นฉบับ ($count รายการ) ออกจากตู้คอนเทนเนอร์ด้วยหรือไม่?"
                )
            },
            confirmButton = {
                Button(
                    onClick = viewModel::confirmDeleteAfterExport,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("ลบออกจากตู้")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissPostExportDeletePrompt) {
                    Text("เก็บไว้ในตู้")
                }
            }
        )
    }

    if (state.postImportDeletePromptItems.isNotEmpty()) {
        val count = state.postImportDeletePromptItems.size
        AlertDialog(
            onDismissRequest = viewModel::dismissPostImportDeletePrompt,
            title = { Text("นำเข้าสำเร็จแล้ว", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "${state.postImportSummary}\n\nต้องการลบไฟล์ต้นทาง ($count รายการ) ออกจากเครื่องด้วยหรือไม่?"
                )
            },
            confirmButton = {
                Button(
                    onClick = viewModel::confirmDeleteImportedOriginals,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("ลบไฟล์ต้นทาง")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissPostImportDeletePrompt) {
                    Text("เก็บต้นฉบับไว้")
                }
            }
        )
    }

    if (state.showHealthDialog && state.shieldStatus != null && state.healthReport != null) {
        HealthInspectorDialog(
            shield = state.shieldStatus,
            report = state.healthReport,
            onDismiss = viewModel::closeHealthInspector,
            onSyncMirrors = viewModel::syncMirrorFatTables,
            onRepairHeaders = viewModel::repairHeadersWithPassword,
            onExportHeaderBackup = viewModel::exportHeaderBackup
        )
    }

    if (showInAppMediaPicker) {
        InAppMediaPickerOverlay(
            onDismiss = { showInAppMediaPicker = false },
            onImportSelected = { items ->
                showInAppMediaPicker = false
                viewModel.importLocalCandidates(items)
            }
        )
    }

    if (showInAppFileBrowser) {
        InAppFileBrowserOverlay(
            onDismiss = { showInAppFileBrowser = false },
            onImportSelected = { items ->
                showInAppFileBrowser = false
                viewModel.importLocalCandidates(items)
            },
            onFallbackSystemPicker = {
                showInAppFileBrowser = false
                importFilesFallbackLauncher.launch(arrayOf("*/*"))
            }
        )
    }

    if (showInAppExportFolderPicker && pendingExportEntries.isNotEmpty()) {
        InAppFolderPickerOverlay(
            exportCount = pendingExportEntries.size,
            onDismiss = {
                showInAppExportFolderPicker = false
                pendingExportEntries = emptyList()
            },
            onSelectFolder = { targetDir ->
                val targets = pendingExportEntries
                showInAppExportFolderPicker = false
                pendingExportEntries = emptyList()
                viewModel.exportEntriesToLocalFolder(targets, targetDir.absolutePath)
            },
            onFallbackSystemPicker = {
                val targets = pendingExportEntries
                showInAppExportFolderPicker = false
                pendingExportEntries = emptyList()
                if (targets.size == 1 && !targets[0].isDirectory) {
                    viewModel.requestExportEntry(targets[0])
                } else {
                    viewModel.requestBatchExport(targets.map { it.path })
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultEntryRow(
    entry: VaultFileEntry,
    canModify: Boolean,
    isSelectionMode: Boolean,
    isSelected: Boolean,
    showParentPath: Boolean = false,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    onOpenExternal: () -> Unit,
    onExport: () -> Unit,
    onRename: () -> Unit,
    onDetails: () -> Unit,
    onDelete: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val isImg = !entry.isDirectory && MediaFileClassifier.isImage(entry.name)
    val isVid = !entry.isDirectory && MediaFileClassifier.isVideo(entry.name)

    Card(
        elevation = CardDefaults.elevatedCardElevation(),
        colors = if (isSelected) {
            CardDefaults.elevatedCardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.52f)
            )
        } else {
            CardDefaults.elevatedCardColors()
        },
        border = if (isSelected) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        },
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onOpen,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                }
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isImg) {
                val thumb by produceState<Bitmap?>(
                    initialValue = VaultThumbnailLoader.getCachedImage(entry),
                    key1 = entry.path,
                    key2 = entry.sizeBytes,
                    key3 = entry.lastModifiedEpochMs
                ) {
                    if (value == null) {
                        value = VaultThumbnailLoader.loadImageThumbnail(entry)
                    }
                }

                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = thumb
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = entry.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            } else if (isVid) {
                var videoBundle by remember(entry.path, entry.sizeBytes, entry.lastModifiedEpochMs) {
                    mutableStateOf(VaultThumbnailLoader.getCachedVideo(entry))
                }
                LaunchedEffect(entry.path, entry.sizeBytes, entry.lastModifiedEpochMs) {
                    if (videoBundle == null || videoBundle!!.frames.size <= 1) {
                        VaultThumbnailLoader.loadVideoPreview(entry) { updated ->
                            videoBundle = updated
                        }
                    }
                }

                val frames = videoBundle?.frames.orEmpty()
                var sceneIdx by remember(entry.path) { mutableIntStateOf(0) }
                LaunchedEffect(entry.path, frames.size) {
                    if (frames.size > 1) {
                        sceneIdx = 0
                        while (true) {
                            delay(1200L)
                            sceneIdx = (sceneIdx + 1) % frames.size
                        }
                    } else {
                        sceneIdx = 0
                    }
                }

                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    if (frames.isNotEmpty()) {
                        val safeIdx = sceneIdx.coerceIn(frames.indices)
                        Crossfade(
                            targetState = safeIdx,
                            animationSpec = tween(durationMillis = 350),
                            label = "videoThumbScene"
                        ) { idx ->
                            val bmp = frames.getOrNull(idx) ?: frames.first()
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = entry.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Default.VideoFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(26.dp)
                        )
                    }

                    // Play badge centered
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.52f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                    }

                    // Bottom bar: scene dots + duration pill
                    val durationMs = videoBundle?.durationMs ?: 0L
                    if (frames.size > 1 || durationMs > 0L) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 3.dp, vertical = 1.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            if (frames.size > 1) {
                                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    for (d in frames.indices) {
                                        Box(
                                            modifier = Modifier
                                                .size(3.5.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (d == sceneIdx % frames.size) {
                                                        Color.White
                                                    } else {
                                                        Color.White.copy(alpha = 0.35f)
                                                    }
                                                )
                                        )
                                    }
                                }
                            } else {
                                Spacer(Modifier.width(1.dp))
                            }
                            if (durationMs > 0L) {
                                Text(
                                    text = formatDurationShort(durationMs),
                                    color = Color.White,
                                    fontSize = 8.5.sp,
                                    lineHeight = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val isPdf = !entry.isDirectory && MediaFileClassifier.isPdf(entry.name)
                    Icon(
                        imageVector = when {
                            entry.isDirectory -> Icons.Default.Folder
                            isPdf -> Icons.Default.PictureAsPdf
                            else -> Icons.AutoMirrored.Filled.InsertDriveFile
                        },
                        contentDescription = null,
                        tint = when {
                            entry.isDirectory -> MaterialTheme.colorScheme.primary
                            isPdf -> Color(0xFFDC2626)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val typeTag = when {
                    entry.isDirectory -> "โฟลเดอร์"
                    isImg -> "รูปภาพ • ${formatBytes(entry.sizeBytes)}"
                    isVid -> "วิดีโอ • ${formatBytes(entry.sizeBytes)}"
                    else -> formatBytes(entry.sizeBytes)
                }
                val parentPrefix = if (showParentPath) {
                    val parent = entry.path.substringBeforeLast('/').ifEmpty { "/" }
                    "$parent • "
                } else {
                    ""
                }
                Text(
                    text = "$parentPrefix$typeTag",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = formatTimestamp(entry.lastModifiedEpochMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isSelectionMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onOpen() }
                )
            } else {
                var menuExpanded by remember { mutableStateOf(false) }
                if (!entry.isDirectory) {
                    IconButton(
                        onClick = onExport,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "ส่งออกไฟล์",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (canModify) {
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "ลบ",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "ตัวเลือกเพิ่มเติม",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (entry.isDirectory) "ดูข้อมูลโฟลเดอร์" else "ดูข้อมูลไฟล์") },
                            leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onDetails()
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(if (canModify) "เปลี่ยนชื่อ" else "เปลี่ยนชื่อ (โหมด Read-Only)")
                            },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                            enabled = canModify,
                            onClick = {
                                menuExpanded = false
                                onRename()
                            }
                        )
                        if (!entry.isDirectory) {
                            DropdownMenuItem(
                                text = { Text("เปิดด้วยแอปอื่น") },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onOpenExternal()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("ส่งออก (Export)") },
                            leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onExport()
                            }
                        )
                        if (canModify) {
                            DropdownMenuItem(
                                text = { Text("ลบ", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenameEntryDialog(
    entry: VaultFileEntry,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var nameInput by remember(entry.path) { mutableStateOf(entry.name) }
    val trimmed = nameInput.trim()
    val errorText = when {
        trimmed.isEmpty() -> "กรุณากรอกชื่อใหม่"
        trimmed == "." || trimmed == ".." -> "ชื่อไฟล์ไม่ถูกต้อง"
        trimmed.length > 255 -> "ชื่อยาวเกิน 255 ตัวอักษร"
        trimmed.any { it in "/\\:*?\"<>|" || it.code < 0x20 } -> "ห้ามใช้อักขระ / \\ : * ? \" < > |"
        else -> null
    }
    val oldExt = if (!entry.isDirectory && entry.name.contains('.')) {
        entry.name.substringAfterLast('.').lowercase(Locale.US)
    } else {
        ""
    }
    val newExt = if (!entry.isDirectory && trimmed.contains('.')) {
        trimmed.substringAfterLast('.').lowercase(Locale.US)
    } else {
        ""
    }
    val extChangedWarning = !entry.isDirectory && oldExt.isNotEmpty() && newExt != oldExt && errorText == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (entry.isDirectory) "เปลี่ยนชื่อโฟลเดอร์" else "เปลี่ยนชื่อไฟล์",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "ชื่อเดิม: ${entry.name}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("ชื่อใหม่") },
                    singleLine = true,
                    isError = errorText != null,
                    modifier = Modifier.fillMaxWidth()
                )
                if (errorText != null) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (extChangedWarning) {
                    Text(
                        text = "หมายเหตุ: นามสกุลเดิมคือ .$oldExt การเปลี่ยนนามสกุลอาจทำให้เปิดไฟล์ไม่ได้",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFD97706)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = errorText == null && trimmed != entry.name,
                onClick = { onConfirm(trimmed) }
            ) {
                Text("บันทึก")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("ยกเลิก") }
        }
    )
}

@Composable
private fun FileDetailsDialog(
    entry: VaultFileEntry,
    canModify: Boolean,
    loadDetails: suspend () -> VaultEntryDetails?,
    computeSha256: suspend () -> String?,
    onRename: () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var details by remember(entry.path) { mutableStateOf<VaultEntryDetails?>(null) }
    var isLoading by remember(entry.path) { mutableStateOf(true) }
    var sha256Hex by remember(entry.path) { mutableStateOf<String?>(null) }
    var isComputingSha by remember(entry.path) { mutableStateOf(false) }

    LaunchedEffect(entry.path) {
        isLoading = true
        details = loadDetails()
        isLoading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (entry.isDirectory) "ข้อมูลโฟลเดอร์" else "ข้อมูลไฟล์",
                    fontWeight = FontWeight.Bold
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DetailInfoRow("ชื่อ", entry.name)
                DetailInfoRow("ตำแหน่งในตู้", entry.path)
                DetailInfoRow(
                    "ประเภท",
                    details?.let {
                        if (entry.isDirectory) it.typeLabel else "${it.typeLabel} (${it.mimeType})"
                    } ?: if (entry.isDirectory) "โฟลเดอร์" else "กำลังตรวจสอบ..."
                )
                if (entry.isDirectory) {
                    val d = details
                    if (isLoading) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("กำลังคำนวณจำนวนไฟล์และขนาดรวม...", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (d != null) {
                        DetailInfoRow(
                            "เนื้อหาด้านใน",
                            "${d.folderFileCount ?: 0} ไฟล์, ${d.folderDirCount ?: 0} โฟลเดอร์ย่อย"
                        )
                        DetailInfoRow(
                            "ขนาดรวม",
                            "${formatBytes(d.folderTotalBytes ?: 0L)} (${String.format(Locale.US, "%,d", d.folderTotalBytes ?: 0L)} ไบต์)"
                        )
                    }
                } else {
                    DetailInfoRow(
                        "ขนาดไฟล์",
                        "${formatBytes(entry.sizeBytes)} (${String.format(Locale.US, "%,d", entry.sizeBytes)} ไบต์)"
                    )
                }
                DetailInfoRow("วันที่สร้าง", formatTimestampFull(entry.createdEpochMs))
                DetailInfoRow("วันที่แก้ไขล่าสุด", formatTimestampFull(entry.lastModifiedEpochMs))
                details?.let { d ->
                    DetailInfoRow("ระบบไฟล์ / Cluster", "${d.fsKindLabel} • Cluster #${entry.firstCluster}")
                    d.mediaResolution?.let { res ->
                        DetailInfoRow("ความละเอียด", res)
                    }
                    d.videoDurationMs?.let { dur ->
                        DetailInfoRow("ความยาววิดีโอ", formatDurationShort(dur))
                    }
                    d.videoBitrateBps?.let { bps ->
                        val mbps = bps / 1_000_000.0
                        val label = if (mbps >= 1.0) {
                            String.format(Locale.US, "%.2f Mbps", mbps)
                        } else {
                            String.format(Locale.US, "%.0f kbps", bps / 1000.0)
                        }
                        DetailInfoRow("บิตเรต", label)
                    }
                    d.exifDateTaken?.let { taken ->
                        DetailInfoRow("วันที่ถ่าย (EXIF)", taken)
                    }
                    d.exifCameraModel?.let { cam ->
                        DetailInfoRow("อุปกรณ์ถ่ายภาพ", cam)
                    }
                }

                if (!entry.isDirectory) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    if (sha256Hex != null) {
                        Text(
                            text = "SHA-256",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = sha256Hex!!,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace
                        )
                    } else {
                        OutlinedButton(
                            enabled = !isComputingSha,
                            onClick = {
                                isComputingSha = true
                                scope.launch {
                                    sha256Hex = computeSha256()
                                    isComputingSha = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (isComputingSha) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("กำลังคำนวณ SHA-256...")
                            } else {
                                Text("ตรวจสอบค่าแฮช SHA-256")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("ปิด") }
        },
        dismissButton = {
            if (canModify) {
                TextButton(onClick = onRename) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("เปลี่ยนชื่อ")
                }
            }
        }
    )
}

@Composable
private fun DetailInfoRow(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun formatTimestampFull(epochMs: Long): String {
    if (epochMs <= 0L) return "-"
    val sdf = SimpleDateFormat("dd MMM yyyy HH:mm:ss", Locale.getDefault())
    return sdf.format(Date(epochMs))
}

@Composable
private fun MoveDestinationDialog(
    sourceDirPath: String,
    selectedPaths: Set<String>,
    listSubdirectories: suspend (String) -> List<VaultFileEntry>,
    onCreateFolder: suspend (String, String) -> Result<String>,
    onDismiss: () -> Unit,
    onConfirmMove: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var browsePath by remember { mutableStateOf("/") }
    var folders by remember { mutableStateOf<List<VaultFileEntry>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var showCreateSubfolder by remember { mutableStateOf(false) }
    var pickerError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(browsePath, refreshTick) {
        isLoading = true
        pickerError = null
        folders = listSubdirectories(browsePath)
        isLoading = false
    }

    val isSameAsSource = browsePath.equals(sourceDirPath, ignoreCase = true)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(
                    "ย้าย ${selectedPaths.size} รายการไปยัง...",
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "ปลายทาง: ${if (browsePath == "/") "Root (/)" else browsePath}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (browsePath != "/") {
                            TextButton(
                                onClick = {
                                    browsePath = browsePath.substringBeforeLast('/').ifEmpty { "/" }
                                },
                                contentPadding = PaddingValues(horizontal = 6.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(2.dp))
                                Text("ขึ้นบน")
                            }
                            TextButton(
                                onClick = { browsePath = "/" },
                                contentPadding = PaddingValues(horizontal = 6.dp)
                            ) {
                                Text("Root (/)")
                            }
                        }
                    }

                    TextButton(
                        onClick = { showCreateSubfolder = true },
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Icon(
                            Icons.Default.CreateNewFolder,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("โฟลเดอร์ใหม่")
                    }
                }

                if (pickerError != null) {
                    Text(
                        text = pickerError!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                HorizontalDivider()

                if (isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    }
                } else if (folders.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(100.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "ไม่มีโฟลเดอร์ย่อยในตำแหน่งนี้",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(folders, key = { it.path }) { folder ->
                            val blocked = selectedPaths.any { sel ->
                                folder.path.equals(sel, ignoreCase = true) ||
                                    folder.path.lowercase().startsWith("${sel.lowercase()}/")
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (blocked) {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !blocked) {
                                        browsePath = folder.path
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = if (blocked) {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = folder.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (blocked) {
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (blocked) {
                                            Text(
                                                text = "โฟลเดอร์นี้กำลังถูกย้าย",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmMove(browsePath) },
                enabled = !isSameAsSource
            ) {
                Text(
                    when {
                        isSameAsSource -> "อยู่โฟลเดอร์นี้อยู่แล้ว"
                        browsePath == "/" -> "ย้ายไป Root (/)"
                        else -> "ย้ายมาที่นี่"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("ยกเลิก") }
        }
    )

    if (showCreateSubfolder) {
        SimpleInputDialog(
            title = "สร้างโฟลเดอร์ปลายทางใหม่",
            label = "ชื่อโฟลเดอร์",
            initialValue = "",
            onDismiss = { showCreateSubfolder = false },
            onConfirm = { name ->
                showCreateSubfolder = false
                scope.launch {
                    val result = onCreateFolder(browsePath, name)
                    result.onSuccess { createdPath ->
                        browsePath = createdPath
                        refreshTick++
                    }.onFailure { err ->
                        pickerError = err.message ?: "สร้างโฟลเดอร์ไม่สำเร็จ"
                    }
                }
            }
        )
    }
}

@Composable
private fun HealthInspectorDialog(
    shield: VolumeShieldStatus,
    report: FatHealthReport,
    onDismiss: () -> Unit,
    onSyncMirrors: () -> Unit,
    onRepairHeaders: (CharArray) -> Unit,
    onExportHeaderBackup: (Uri, CharArray) -> Unit
) {
    var confirmPassword by remember { mutableStateOf("") }
    var pendingAction by remember { mutableStateOf<String?>(null) } // "repair" or "export"

    val headerBackupSaver = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null && confirmPassword.isNotEmpty()) {
            val chars = confirmPassword.toCharArray()
            confirmPassword = ""
            pendingAction = null
            onExportHeaderBackup(uri, chars)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("รายงานสุขภาพ & ระบบกันพัง", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                HealthRow(
                    label = "Primary Header (Offset 0)",
                    ok = shield.primaryHeaderValid,
                    detail = if (shield.primaryHeaderValid) "สมบูรณ์ (CRC-32 ตรง)" else "เสียหาย! กู้ชีพด้วย Backup Header"
                )
                HealthRow(
                    label = "Embedded Backup Header (S - 128KB)",
                    ok = shield.embeddedBackupHeaderValid,
                    detail = if (shield.embeddedBackupHeaderValid) "พร้อมใช้งาน" else "ไม่สมบูรณ์"
                )
                HealthRow(
                    label = "โครงสร้างสำรองระบบไฟล์ (${report.fsKind.label})",
                    ok = report.fatMirrorsMatch,
                    detail = if (report.fatMirrorsMatch) "ซิงก์ตรงกัน 100%" else "ตารางหลักและสำรองไม่ตรงกัน"
                )
                HealthRow(
                    label = "โครงสร้างสายโซ่ Cluster",
                    ok = report.crossLinkedClusters == 0 && report.invalidChainEntries == 0,
                    detail = "ไฟล์ ${report.totalFiles} รายการ, โฟลเดอร์ ${report.totalDirectories} รายการ, Cross-links: ${report.crossLinkedClusters}"
                )
                HealthRow(
                    label = "Write-Ahead Rollback Journal",
                    ok = shield.pendingJournal == null,
                    detail = if (shield.pendingJournal == null) "สะอาด (fsync ครบถ้วน)" else "มีรายการค้างรอ Rollback"
                )

                val usedBytes = report.totalCapacityBytes - report.freeSpaceBytes
                Text(
                    text = "พื้นที่ใช้งาน: ${formatBytes(usedBytes)} / ${formatBytes(report.totalCapacityBytes)} (Cluster ${report.clusterSizeBytes / 1024.0} KB)",
                    style = MaterialTheme.typography.bodySmall
                )
                LinearProgressIndicator(
                    progress = {
                        if (report.totalCapacityBytes > 0) {
                            (usedBytes.toFloat() / report.totalCapacityBytes.toFloat()).coerceIn(0f, 1f)
                        } else 0f
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (!report.fatMirrorsMatch && !shield.isReadOnlyShieldActive) {
                    Button(onClick = onSyncMirrors, modifier = Modifier.fillMaxWidth()) {
                        Text("ซ่อมแซมตารางสำรอง FAT2 ทันที")
                    }
                }

                HorizontalDivider()
                Text(
                    "เครื่องมือสำรอง / ซ่อมแซม Volume Header (ต้องยืนยันรหัสผ่านโวลุ่ม):",
                    style = MaterialTheme.typography.labelMedium
                )
                OutlinedTextField(
                    value = confirmPassword,
                    onValueChange = { confirmPassword = it },
                    label = { Text("รหัสผ่านโวลุ่มสำหรับเข้ารหัส Salt ใหม่") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            pendingAction = "export"
                            headerBackupSaver.launch("header_backup.vcbak")
                        },
                        enabled = confirmPassword.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("สำรอง .vcbak")
                    }

                    if (!shield.isReadOnlyShieldActive) {
                        Button(
                            onClick = {
                                val chars = confirmPassword.toCharArray()
                                confirmPassword = ""
                                onRepairHeaders(chars)
                            },
                            enabled = confirmPassword.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("ซ่อม Header")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("ปิดหน้าต่าง") }
        }
    )
}

@Composable
private fun HealthRow(label: String, ok: Boolean, detail: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = if (ok) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(8.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SimpleInputDialog(
    title: String,
    label: String,
    initialValue: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(text.trim()) },
                enabled = text.isNotBlank()
            ) {
                Text("ตกลง")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("ยกเลิก") }
        }
    )
}

@Composable
private fun NoteEditorDialog(
    initialFileName: String,
    initialContent: String,
    isNewFile: Boolean,
    canSave: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var fileName by remember { mutableStateOf(initialFileName) }
    var content by remember { mutableStateOf(initialContent) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (isNewFile) "สร้างโน้ตข้อความเข้ารหัส" else fileName.substringAfterLast('/'),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isNewFile) {
                    OutlinedTextField(
                        value = fileName,
                        onValueChange = { fileName = it },
                        label = { Text("ชื่อไฟล์ (เช่น บันทึกลับ.txt)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("เนื้อหา (ถอดรหัสใน RAM 100%)") },
                    readOnly = !canSave,
                    minLines = 6,
                    maxLines = 14,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            if (canSave) {
                Button(
                    onClick = { onSave(fileName.trim(), content) },
                    enabled = fileName.isNotBlank()
                ) {
                    Text("บันทึกแบบ Atomic")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("ปิด") }
        }
    )
}

@Composable
private fun MessageBanners(
    statusBanner: String?,
    errorMessage: String?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (errorMessage != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = null)
                    }
                }
            }
        }
        if (statusBanner != null) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = statusBanner,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = null)
                    }
                }
            }
        }
    }
}

@Composable
private fun BusyOverlay(
    message: String,
    progress: Float?,
    canCancel: Boolean = false,
    onCancel: () -> Unit = {}
) {
    Surface(
        color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.65f),
        modifier = Modifier.fillMaxSize()
    ) {
        Box(contentAlignment = Alignment.Center) {
            ElevatedCard(modifier = Modifier.padding(32.dp)) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CircularProgressIndicator()
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (canCancel) {
                        OutlinedButton(onClick = onCancel) {
                            Text("ยกเลิก")
                        }
                    }
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.2f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}

private fun formatTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return "-"
    return SimpleDateFormat("dd MMM yyyy HH:mm", Locale.getDefault()).format(Date(epochMs))
}

private fun formatDurationShort(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}

private fun openAppNotificationSettings(context: android.content.Context) {
    val notifIntent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val fallbackIntent = android.content.Intent(
        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        android.net.Uri.fromParts("package", context.packageName, null)
    ).apply {
        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(notifIntent) }
        .onFailure { runCatching { context.startActivity(fallbackIntent) } }
}

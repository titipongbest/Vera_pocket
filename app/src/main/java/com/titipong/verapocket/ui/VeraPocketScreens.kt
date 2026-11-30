package com.titipong.verapocket.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Security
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
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.titipong.verapocket.crypto.VeraCryptCipher
import com.titipong.verapocket.crypto.VeraCryptHash
import com.titipong.verapocket.fs.FatHealthReport
import com.titipong.verapocket.fs.VaultFileEntry
import com.titipong.verapocket.guard.VolumeShieldStatus
import com.titipong.verapocket.service.RecentContainerItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        viewModel.completeExportEntry(uri)
    }

    LaunchedEffect(state.pendingExportEntry) {
        val entry = state.pendingExportEntry
        if (entry != null) {
            exportFileLauncher.launch(entry.name)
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
                            Text(
                                text = "VeraPocket",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Offline VeraCrypt Vault • Anti-Corruption Guard",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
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
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                MessageBanners(
                    statusBanner = state.statusBanner,
                    errorMessage = state.errorMessage,
                    onDismiss = viewModel::clearMessages
                )
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.HealthAndSafety,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "ระบบกัน Container พัง 5 ชั้น (Active Guard)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Spacer(Modifier.height(6.dp))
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

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = onPickContainer,
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("เปิดไฟล์ .hc / .vc")
                    }

                    OutlinedButton(
                        onClick = { showCreateDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("สร้างใหม่")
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
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                            val localCtx = androidx.compose.ui.platform.LocalContext.current
                            var notifGranted by remember {
                                mutableStateOf(
                                    androidx.core.content.ContextCompat.checkSelfPermission(
                                        localCtx,
                                        android.Manifest.permission.POST_NOTIFICATIONS
                                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                )
                            }
                            val notifPermLauncher = rememberLauncherForActivityResult(
                                contract = ActivityResultContracts.RequestPermission()
                            ) { granted ->
                                notifGranted = granted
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
                                            "กรุณาอนุญาตการแจ้งเตือนเพื่อให้ปุ่มล็อกแสดงในแถบสถานะ"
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
                                            notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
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
    var sizeMb by rememberSaveable { mutableIntStateOf(16) }
    var cipherName by rememberSaveable { mutableStateOf(VeraCryptCipher.AES_256.name) }
    var hashName by rememberSaveable { mutableStateOf(VeraCryptHash.SHA_512.name) }
    val cipher = VeraCryptCipher.valueOf(cipherName)
    val hash = VeraCryptHash.valueOf(hashName)
    var pimText by rememberSaveable { mutableStateOf("") }
    var volumeLabel by rememberSaveable { mutableStateOf("VERAPOCKET") }
    var password by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }

    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri != null) {
            val pwChars = password.toCharArray()
            password = ""
            confirmPassword = ""
            onCreateConfirmed(
                uri,
                sizeMb,
                pwChars,
                cipher,
                hash,
                pimText.toIntOrNull() ?: 0,
                volumeLabel
            )
        }
    }

    val passwordsValid = password.length >= 4 && password == confirmPassword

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
                    listOf(4, 16, 64, 128, 256).forEach { mb ->
                        FilterChip(
                            selected = sizeMb == mb,
                            onClick = { sizeMb = mb },
                            label = { Text("$mb MB") }
                        )
                    }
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
                enabled = passwordsValid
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
    val openExternally: (VaultFileEntry) -> Unit = { entry ->
        viewModel.openEntryExternally(context, entry)
    }

    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showNewNoteDialog by remember { mutableStateOf(false) }
    var showMediaImportDialog by remember { mutableStateOf(false) }
    var fabExpanded by remember { mutableStateOf(false) }

    val importVisualMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importExternalFiles(uris)
    }

    val importFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.importExternalFiles(uris)
    }

    BackHandler(enabled = state.currentPath != "/" && state.previewContent == null) {
        viewModel.navigateUp()
    }

    val isReadOnly = state.shieldStatus?.isReadOnlyShieldActive ?: true
    val filteredEntries = remember(state.directoryEntries, state.activeMediaFilter) {
        state.directoryEntries.filter { MediaFileClassifier.matchesFilter(it, state.activeMediaFilter) }
    }
    val imageCount = remember(state.directoryEntries) {
        state.directoryEntries.count { !it.isDirectory && MediaFileClassifier.isImage(it.name) }
    }
    val videoCount = remember(state.directoryEntries) {
        state.directoryEntries.count { !it.isDirectory && MediaFileClassifier.isVideo(it.name) }
    }
    val siblingImages = remember(state.directoryEntries) {
        state.directoryEntries.filter { !it.isDirectory && MediaFileClassifier.isImage(it.name) }
    }
    val siblingVideos = remember(state.directoryEntries) {
        state.directoryEntries.filter { !it.isDirectory && MediaFileClassifier.isVideo(it.name) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    AssistChip(
                        onClick = { viewModel.toggleReadOnlyShield(!isReadOnly) },
                        label = {
                            Text(if (isReadOnly) "Read-Only" else "Safe Write")
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isReadOnly) Icons.Default.Shield else Icons.Default.Edit,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        colors = AssistChipDefaults.assistChipColors(
                            containerColor = if (isReadOnly) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.2f)
                            }
                        )
                    )
                    IconButton(onClick = viewModel::openHealthInspector) {
                        Icon(
                            imageVector = Icons.Default.HealthAndSafety,
                            contentDescription = "ตรวจสอบสุขภาพคอนเทนเนอร์",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = viewModel::lockVault) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "ล็อกโวลุ่มทันที",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            if (!isReadOnly) {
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
                                    showMediaImportDialog = true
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
                                    importFilesLauncher.launch(arrayOf("*/*"))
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
            MessageBanners(
                statusBanner = state.statusBanner,
                errorMessage = state.errorMessage,
                onDismiss = viewModel::clearMessages,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )

            val pendingJournal = state.shieldStatus?.pendingJournal
            if (pendingJournal != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = MaterialTheme.shapes.small
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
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

            // Breadcrumb bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { viewModel.navigateToDirectory("/") }) {
                    Text("Root (/)", fontWeight = FontWeight.Bold)
                }
                val segments = state.currentPath.trim('/').split('/').filter { it.isNotEmpty() }
                var running = ""
                for (seg in segments) {
                    running += "/$seg"
                    val target = running
                    Text("/", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { viewModel.navigateToDirectory(target) }) {
                        Text(seg)
                    }
                }
            }

            // In-app Media Filter bar (All / Photos / Videos / Other)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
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
                            Icons.Default.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = when {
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
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredEntries, key = { it.path }) { entry ->
                        VaultEntryRow(
                            entry = entry,
                            canModify = !isReadOnly,
                            onOpen = { viewModel.openEntryInMemory(entry) },
                            onOpenExternal = { openExternally(entry) },
                            onExport = { viewModel.requestExportEntry(entry) },
                            onDelete = { viewModel.deleteEntry(entry) }
                        )
                    }
                }
            }
        }
    }

    if (showMediaImportDialog) {
        InAppMediaImportDialog(
            onDismiss = { showMediaImportDialog = false },
            onPickImagesOnly = {
                showMediaImportDialog = false
                importVisualMediaLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onPickVideosOnly = {
                showMediaImportDialog = false
                importVisualMediaLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                )
            },
            onPickImagesAndVideos = {
                showMediaImportDialog = false
                importVisualMediaLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
            }
        )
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
                    onNavigateTo = viewModel::openEntryInMemory,
                    onOpenExternal = { openExternally(preview.entry) },
                    onExport = { viewModel.requestExportEntry(preview.entry) },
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
                    onExport = { viewModel.requestExportEntry(preview.entry) },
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
                                onClick = { viewModel.requestExportEntry(preview.entry) },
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
}

@Composable
private fun VaultEntryRow(
    entry: VaultFileEntry,
    canModify: Boolean,
    onOpen: () -> Unit,
    onOpenExternal: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit
) {
    val isImg = !entry.isDirectory && MediaFileClassifier.isImage(entry.name)
    val isVid = !entry.isDirectory && MediaFileClassifier.isVideo(entry.name)

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isImg || isVid) {
                val thumb by produceState<Bitmap?>(
                    initialValue = VaultThumbnailLoader.getCached(entry),
                    key1 = entry.path,
                    key2 = entry.sizeBytes,
                    key3 = entry.lastModifiedEpochMs
                ) {
                    if (value == null) {
                        value = VaultThumbnailLoader.loadThumbnail(entry)
                    }
                }

                Box(
                    modifier = Modifier
                        .size(52.dp)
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
                            imageVector = if (isImg) Icons.Default.Image else Icons.Default.VideoFile,
                            contentDescription = null,
                            tint = if (isImg) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.secondary
                            },
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    if (isVid) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.58f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (entry.isDirectory) {
                            Icons.Default.Folder
                        } else {
                            Icons.AutoMirrored.Filled.InsertDriveFile
                        },
                        contentDescription = null,
                        tint = if (entry.isDirectory) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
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
                Text(
                    text = "$typeTag • ${formatTimestamp(entry.lastModifiedEpochMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!entry.isDirectory) {
                IconButton(
                    onClick = onOpenExternal,
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "เปิดด้วยแอปอื่น",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onExport,
                    modifier = Modifier.size(38.dp)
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
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "ลบ",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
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

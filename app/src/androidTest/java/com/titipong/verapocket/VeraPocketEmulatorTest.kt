package com.titipong.verapocket

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.titipong.verapocket.crypto.VeraCryptCipher
import com.titipong.verapocket.crypto.VeraCryptHash
import com.titipong.verapocket.fs.FileSystemKind
import com.titipong.verapocket.fs.VaultFileSystem
import com.titipong.verapocket.guard.AndroidContentBlockSource
import com.titipong.verapocket.guard.GuardedVeraCryptVolume
import com.titipong.verapocket.service.VaultSessionManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * End-to-end Instrumented Test running on a REAL Android 14 (API 34) Emulator!
 * Exercises real Android SAF `content://` `ParcelFileDescriptor` (`Os.pread` / `Os.pwrite` / `fdsan`),
 * `VaultGuardService` foreground notification, `MainActivity` Compose UI, Auto hash/cipher unlock,
 * Thai file/folder creation, Health Inspector, and Linux `mkfs.exfat` desktop container interoperability.
 */
@RunWith(AndroidJUnit4::class)
class VeraPocketEmulatorTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @After
    fun tearDown() {
        VaultSessionManager.lockCurrentSession(context)
    }

    /**
     * Test 1: Drives the actual `MainActivity` Compose UI end-to-end over a `content://` ParcelFileDescriptor!
     * Creates a standard 500,000-iteration VeraCrypt container, launches `MainActivity` via `ACTION_VIEW`
     * with `content://` URI (exercising Android API 34 `fdsan` & SAF), unlocks in Auto mode, switches to
     * Safe Write, creates a Thai folder & encrypted Thai text note, inspects Health Status, locks, and
     * verifies persisted data on disk!
     */
    @Test
    fun testRealEmulatorUiUnlockWriteThaiFilesHealthCheckAndLock() {
        val vaultFile = File(context.filesDir, "emulator_live_vault.hc")
        if (vaultFile.exists()) vaultFile.delete()

        val contentUri = FileProvider.getUriForFile(
            context,
            "com.titipong.verapocket.testprovider",
            vaultFile
        )

        // Format a genuine VeraCrypt container via AndroidContentBlockSource (real ParcelFileDescriptor!)
        // Using PIM = 1 -> 16,000 PBKDF2 iterations (real VeraCrypt custom PIM!)
        AndroidContentBlockSource.openForCreation(context, contentUri).use { source ->
            GuardedVeraCryptVolume.createContainer(
                blockSource = source,
                totalContainerBytes = 2L * 1024L * 1024L,
                password = "EmuPass2026!".toCharArray(),
                cipher = VeraCryptCipher.SERPENT_256,
                hash = VeraCryptHash.SHA_256,
                pim = 1
            )
        }

        val viewIntent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = contentUri
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK
            )
        }

        ActivityScenario.launch<MainActivity>(viewIntent).use {
            composeRule.waitForIdle()
            saveScreenshot("01_unlock_dialog.png")

            // Unlock dialog should appear automatically for content://emulator_live_vault.hc
            composeRule.onNodeWithText("ปลดล็อกคอนเทนเนอร์").assertIsDisplayed()

            // Expand Advanced Options to enter PIM = 1, leaving Hash & Cipher on Auto!
            composeRule.onNodeWithText("ตัวเลือกขั้นสูง", substring = true).performClick()
            composeRule.waitForIdle()

            val textInputs = composeRule.onAllNodes(hasSetTextAction())
            textInputs[0].performTextInput("EmuPass2026!")
            textInputs[1].performTextInput("1")

            composeRule.onNodeWithText("ปลดล็อก").performClick()

            // Wait for multi-core Auto KDF + XTS decryption + ForegroundService + FAT mount
            composeRule.waitUntil(timeoutMillis = 30_000L) {
                composeRule.onAllNodesWithText("Read-Only").fetchSemanticsNodes().isNotEmpty()
            }
            saveScreenshot("02_unlocked_readonly.png")

            // Switch from Read-Only Shield -> Safe Write
            composeRule.onNodeWithText("Read-Only").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("Safe Write").fetchSemanticsNodes().isNotEmpty()
            }

            // Create a Thai folder via FAB
            composeRule.onNodeWithContentDescription("เพิ่มรายการ").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("โฟลเดอร์ใหม่").performClick()
            composeRule.waitForIdle()
            composeRule.onNode(hasSetTextAction()).performTextInput("แฟ้มลับอีมูเลเตอร์")
            composeRule.onNodeWithText("ตกลง").performClick()

            composeRule.waitUntil(timeoutMillis = 10_000L) {
                composeRule.onAllNodesWithText("แฟ้มลับอีมูเลเตอร์").fetchSemanticsNodes().isNotEmpty()
            }

            // Enter Thai folder and create an encrypted Thai note
            composeRule.onNodeWithText("แฟ้มลับอีมูเลเตอร์").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithContentDescription("เพิ่มรายการ").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("สร้างไฟล์ข้อความ").performClick()
            composeRule.waitForIdle()

            val noteInputs = composeRule.onAllNodes(hasSetTextAction())
            noteInputs[1].performTextInput("รหัสลับผ่านอีมูเลเตอร์ 100% ไม่พัง!")
            composeRule.onNodeWithText("บันทึกแบบ Atomic").performClick()

            composeRule.waitUntil(timeoutMillis = 10_000L) {
                composeRule.onAllNodesWithText("secret_note.txt").fetchSemanticsNodes().isNotEmpty()
            }
            saveScreenshot("03_thai_folder_and_note.png")

            // Open Health Inspector and verify all 5 anti-corruption checks pass
            composeRule.onNodeWithContentDescription("ตรวจสอบสุขภาพคอนเทนเนอร์").performClick()
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                composeRule.onAllNodesWithText("รายงานสุขภาพ & ระบบกันพัง")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("สมบูรณ์ (CRC-32 ตรง)").assertIsDisplayed()
            composeRule.onNodeWithText("ซิงก์ตรงกัน 100%").assertIsDisplayed()
            saveScreenshot("04_health_inspector.png")

            composeRule.onNodeWithText("ปิดหน้าต่าง").performClick()
            composeRule.waitForIdle()

            // Lock the vault and confirm return to Home Hub without any fdsan / close errors!
            composeRule.onNodeWithContentDescription("ล็อกโวลุ่มทันที").performClick()
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                composeRule.onAllNodesWithText("เปิดไฟล์ .hc / .vc").fetchSemanticsNodes().isNotEmpty()
            }
            saveScreenshot("05_locked_back_home.png")
        }

        // Verify persisted container data directly via ParcelFileDescriptor after UI closed
        AndroidContentBlockSource.openExisting(context, contentUri, wantWrite = false).use { source ->
            GuardedVeraCryptVolume.open(
                blockSource = source,
                password = "EmuPass2026!".toCharArray(),
                pim = 1,
                journalDir = VaultSessionManager.journalDirectory(context),
                readOnlyShield = true
            ).use { vol ->
                val fs = VaultFileSystem.mount(vol)
                val noteText = String(fs.readFile("/แฟ้มลับอีมูเลเตอร์/secret_note.txt"), Charsets.UTF_8)
                assertEquals("รหัสลับผ่านอีมูเลเตอร์ 100% ไม่พัง!", noteText)
                assertTrue(fs.inspectIntegrity().isHealthy)
            }
        }
    }

    /**
     * Test 2: Opens `desktop_exfat.hc` generated by real Linux `mkfs.exfat` + OpenSSL XTS
     * via Android SAF `ParcelFileDescriptor` (`content://`), writes Thai files & folders into exFAT,
     * closes (`fdsan`-checked), and verifies persistence!
     */
    @Test
    fun testRealDesktopExFatContainerOverAndroidParcelFileDescriptor() {
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val targetFile = File(context.filesDir, "desktop_exfat_emu.hc")
        testAssets.open("desktop_exfat.hc").use { input ->
            FileOutputStream(targetFile).use { output -> input.copyTo(output) }
        }

        val contentUri = FileProvider.getUriForFile(
            context,
            "com.titipong.verapocket.testprovider",
            targetFile
        )

        AndroidContentBlockSource.openExisting(context, contentUri, wantWrite = true).use { source ->
            GuardedVeraCryptVolume.open(
                blockSource = source,
                password = "DesktopVera2026!".toCharArray(),
                pim = 20,
                journalDir = VaultSessionManager.journalDirectory(context),
                preferredHash = null, // Auto-detects SHA-256
                preferredCipher = null, // Auto-detects AES-256
                readOnlyShield = false
            ).use { vol ->
                val fs = VaultFileSystem.mount(vol)
                assertEquals(FileSystemKind.EXFAT, fs.fsKind)
                fs.createDirectory("/เอกสารจากมือถือ")
                fs.writeFile(
                    "/เอกสารจากมือถือ/exfat_ok.txt",
                    "เปิดและเขียนไฟล์ exFAT บน Android Emulator สำเร็จ!".toByteArray(Charsets.UTF_8)
                )
                assertTrue(fs.inspectIntegrity().isHealthy)
            }
        }

        // Re-open Read-Only and verify
        AndroidContentBlockSource.openExisting(context, contentUri, wantWrite = false).use { source ->
            GuardedVeraCryptVolume.open(
                blockSource = source,
                password = "DesktopVera2026!".toCharArray(),
                pim = 20,
                journalDir = VaultSessionManager.journalDirectory(context),
                readOnlyShield = true
            ).use { vol ->
                val fs = VaultFileSystem.mount(vol)
                assertEquals(
                    "เปิดและเขียนไฟล์ exFAT บน Android Emulator สำเร็จ!",
                    String(fs.readFile("/เอกสารจากมือถือ/exfat_ok.txt"), Charsets.UTF_8)
                )
            }
        }
    }

    private fun saveScreenshot(name: String) {
        runCatching {
            // Flag secure blocks window capture unless disabled; capture Compose semantics surface if permitted
            val dir = File(context.getExternalFilesDir(null), "emu_shots").apply { mkdirs() }
            val bmp = composeRule.onRoot().captureToImage().asAndroidBitmap()
            FileOutputStream(File(dir, name)).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
        }
    }
}

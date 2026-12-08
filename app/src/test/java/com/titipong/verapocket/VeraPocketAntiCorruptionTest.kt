package com.titipong.verapocket

import com.titipong.verapocket.crypto.KeyfileProcessor
import com.titipong.verapocket.crypto.VeraCryptCipher
import com.titipong.verapocket.crypto.VeraCryptHash
import com.titipong.verapocket.crypto.XtsEngine
import com.titipong.verapocket.fs.FileSystemKind
import com.titipong.verapocket.fs.VaultFileSystem
import com.titipong.verapocket.guard.FileChannelBlockSource
import com.titipong.verapocket.guard.GuardedVeraCryptVolume
import com.titipong.verapocket.guard.InMemoryBlockSource
import com.titipong.verapocket.guard.ReadOnlyShieldException
import com.titipong.verapocket.guard.WriteAheadJournal
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

class VeraPocketAntiCorruptionTest {

    @Test
    fun testAllSingleAndCascadeXtsCiphersMultiSectorRoundtrip() {
        for (cipher in VeraCryptCipher.entries) {
            val keys = ByteArray(cipher.xtsTotalKeyBytes) { idx -> (idx * 7 + 3).toByte() }
            val original = ByteArray(1536) { idx -> (idx xor 0x5A).toByte() }
            val buf = original.copyOf()

            XtsEngine(cipher, keys).use { engine ->
                assertFalse(engine.isVulnerableIdenticalKeyPair())
                engine.encryptBuffer(buf, 0, buf.size, startDataUnitNo = 256L)
                assertFalse(buf.contentEquals(original))
                engine.decryptBuffer(buf, 0, buf.size, startDataUnitNo = 256L)
                assertArrayEquals("XTS roundtrip failed for $cipher", original, buf)
            }
        }
    }

    @Test
    fun testOpenSslAes256XtsExactInteroperabilityAtDataUnit256() {
        val k1 = ByteArray(32) { it.toByte() }
        val k2 = ByteArray(32) { (it + 32).toByte() }
        val pt = ByteArray(512) { ((it * 17 + 5) and 0xFF).toByte() }
        val expectedFirst32 = hexToBytes(
            "0bac51710c9a246d7a9d1d6d04d9565456e00098ac15b74deb0b7af626e7ec07"
        )

        val working = pt.copyOf()
        XtsEngine(VeraCryptCipher.AES_256, k1 + k2).use { xts ->
            xts.encryptBuffer(working, 0, working.size, startDataUnitNo = 256L)
            assertArrayEquals(expectedFirst32, working.copyOfRange(0, 32))
            xts.decryptBuffer(working, 0, working.size, startDataUnitNo = 256L)
            assertArrayEquals(pt, working)
        }
    }

    @Test
    fun testKeyfilePoolOrderIndependence() {
        val kfA = ByteArray(2048) { (it * 13 + 1).toByte() }
        val kfB = ByteArray(512) { (it * 29 + 9).toByte() }
        val pw = "MySecretไทย123".toByteArray(Charsets.UTF_8)

        val mixedAB = KeyfileProcessor.applyKeyfiles(
            pw,
            listOf({ ByteArrayInputStream(kfA) }, { ByteArrayInputStream(kfB) })
        )
        val mixedBA = KeyfileProcessor.applyKeyfiles(
            pw,
            listOf({ ByteArrayInputStream(kfB) }, { ByteArrayInputStream(kfA) })
        )
        assertArrayEquals(mixedAB, mixedBA)
        assertEquals(64, mixedAB.size)
    }

    @Test
    fun testAutoHashAndCascadeCipherDetectionWithThaiFiles() {
        val journalDir = Files.createTempDirectory("vp_journal_test1").toFile()
        val containerSize = 2L * 1024L * 1024L
        val rawBytes = ByteArray(containerSize.toInt())
        val fastIterations = 1000

        // Create with Cascade Cipher AES(Twofish(Serpent)) + Whirlpool
        GuardedVeraCryptVolume.createContainer(
            blockSource = InMemoryBlockSource(rawBytes, "mem://thai_vault.hc"),
            totalContainerBytes = containerSize,
            password = "correct-horse-battery".toCharArray(),
            cipher = VeraCryptCipher.AES_TWOFISH_SERPENT,
            hash = VeraCryptHash.WHIRLPOOL,
            overrideIterations = fastIterations
        )

        // Unlock with preferredHash = null (Auto) and preferredCipher = null (Auto)!
        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://thai_vault.hc"),
            password = "correct-horse-battery".toCharArray(),
            journalDir = journalDir,
            preferredHash = null,
            preferredCipher = null,
            readOnlyShield = true,
            overrideIterations = fastIterations
        ).use { volume ->
            assertEquals(VeraCryptCipher.AES_TWOFISH_SERPENT, volume.getShieldStatus().cipher)
            assertEquals(VeraCryptHash.WHIRLPOOL, volume.getShieldStatus().hash)

            val fs = VaultFileSystem.mount(volume)
            assertEquals(FileSystemKind.FAT12, fs.fsKind)

            assertThrows(ReadOnlyShieldException::class.java) {
                fs.writeFile("/blocked.txt", "nope".toByteArray())
            }

            volume.setReadOnlyShield(false)
            fs.createDirectory("/เอกสารลับ")
            val secretMessage = "ข้อมูลสำคัญภาษาไทย ปลอดภัย 100% ใน VeraPocket!"
            fs.writeFile("/เอกสารลับ/บันทึก_2026.txt", secretMessage.toByteArray(Charsets.UTF_8))

            val bigPayload = ByteArray(15_000) { (it * 31).toByte() }
            fs.writeFile("/binary_payload.bin", bigPayload)

            val health = fs.inspectIntegrity()
            assertTrue(health.isHealthy)
            assertTrue(health.fatMirrorsMatch)
            assertEquals(0, health.crossLinkedClusters)
            assertEquals(2, health.totalFiles)
            assertEquals(1, health.totalDirectories)
        }

        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://thai_vault.hc"),
            password = "correct-horse-battery".toCharArray(),
            journalDir = journalDir,
            preferredHash = null,
            preferredCipher = null,
            readOnlyShield = true,
            overrideIterations = fastIterations
        ).use { volume ->
            val fs = VaultFileSystem.mount(volume)
            val subItems = fs.listDirectory("/เอกสารลับ")
            assertEquals(1, subItems.size)
            assertEquals("บันทึก_2026.txt", subItems[0].name)
            val text = String(fs.readFile("/เอกสารลับ/บันทึก_2026.txt"), Charsets.UTF_8)
            assertEquals("ข้อมูลสำคัญภาษาไทย ปลอดภัย 100% ใน VeraPocket!", text)
        }
    }

    @Test
    fun testMidWritePowerLossAndAtomicJournalRollback() {
        val journalDir = Files.createTempDirectory("vp_journal_crash").toFile()
        val containerSize = 4L * 1024L * 1024L
        val rawBytes = ByteArray(containerSize.toInt())
        val sourceId = "usb://sandisk_otg/important.hc"
        val fastIter = 1000

        GuardedVeraCryptVolume.createContainer(
            blockSource = InMemoryBlockSource(rawBytes, sourceId),
            totalContainerBytes = containerSize,
            password = "usb-safe-password".toCharArray(),
            cipher = VeraCryptCipher.TWOFISH_256,
            hash = VeraCryptHash.BLAKE2S_256,
            overrideIterations = fastIter
        )

        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, sourceId),
            password = "usb-safe-password".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { vol ->
            val fs = VaultFileSystem.mount(vol)
            fs.writeFile("/baseline_contract.txt", "DO NOT CORRUPT THIS CONTRACT".toByteArray())
        }

        val cleanSnapshotBeforeCrash = rawBytes.copyOf()

        val faultyUsbSource = InMemoryBlockSource(
            data = rawBytes,
            sourceId = sourceId,
            canWrite = true,
            failAfterSectorWrites = 3
        )

        GuardedVeraCryptVolume.open(
            blockSource = faultyUsbSource,
            password = "usb-safe-password".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { vol ->
            val fs = VaultFileSystem.mount(vol)
            assertThrows(IOException::class.java) {
                fs.writeFile("/interrupted_large.bin", ByteArray(8192) { 0x42 })
            }
        }

        assertFalse(rawBytes.contentEquals(cleanSnapshotBeforeCrash))

        val pending = WriteAheadJournal.inspectPendingJournal(journalDir, sourceId)
        assertNotNull("Expected prepared rollback journal after mid-write crash", pending)

        val restoredSectors = WriteAheadJournal.rollback(
            pending!!.journalFile,
            InMemoryBlockSource(rawBytes, sourceId, canWrite = true)
        )
        assertTrue(restoredSectors > 3)
        assertNull(WriteAheadJournal.inspectPendingJournal(journalDir, sourceId))
        assertArrayEquals(cleanSnapshotBeforeCrash, rawBytes)

        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, sourceId),
            password = "usb-safe-password".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = true,
            overrideIterations = fastIter
        ).use { vol ->
            val fs = VaultFileSystem.mount(vol)
            assertTrue(fs.inspectIntegrity().isHealthy)
            assertEquals("DO NOT CORRUPT THIS CONTRACT", String(fs.readFile("/baseline_contract.txt")))
        }
    }

    @Test
    fun testCorruptedPrimaryHeaderAutoRescueAndRepair() {
        val journalDir = Files.createTempDirectory("vp_header_rescue").toFile()
        val containerSize = 2L * 1024L * 1024L
        val rawBytes = ByteArray(containerSize.toInt())
        val fastIter = 1000

        GuardedVeraCryptVolume.createContainer(
            blockSource = InMemoryBlockSource(rawBytes, "mem://header_test.hc"),
            totalContainerBytes = containerSize,
            password = "rescue-me-999".toCharArray(),
            cipher = VeraCryptCipher.SERPENT_256,
            hash = VeraCryptHash.SHA_256,
            overrideIterations = fastIter
        )

        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://header_test.hc"),
            password = "rescue-me-999".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { vol ->
            VaultFileSystem.mount(vol).writeFile("/secret_key.txt", "MASTER_SEED_XYZ".toByteArray())
        }

        for (i in 0 until 1024) {
            rawBytes[i] = 0xFF.toByte()
        }

        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://header_test.hc"),
            password = "rescue-me-999".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { rescuedVol ->
            assertTrue(rescuedVol.openedViaBackupHeader)
            assertFalse(rescuedVol.getShieldStatus().primaryHeaderValid)

            val fs = VaultFileSystem.mount(rescuedVol)
            assertEquals("MASTER_SEED_XYZ", String(fs.readFile("/secret_key.txt")))

            rescuedVol.repairBothVolumeHeaders("rescue-me-999".toCharArray())
            assertTrue(rescuedVol.getShieldStatus().primaryHeaderValid)
        }

        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://header_test.hc"),
            password = "rescue-me-999".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = true,
            overrideIterations = fastIter
        ).use { repairedVol ->
            assertFalse(repairedVol.openedViaBackupHeader)
            assertTrue(repairedVol.getShieldStatus().primaryHeaderValid)
            val fs = VaultFileSystem.mount(repairedVol)
            assertEquals("MASTER_SEED_XYZ", String(fs.readFile("/secret_key.txt")))
        }
    }

    /**
     * Verifies ExFatFileSystem mounts, writes Thai folders/files, and reads back cleanly on a real
     * Linux `mkfs.exfat` + OpenSSL XTS VeraCrypt container if generated at `app/src/androidTest/assets/desktop_exfat.hc`.
     */
    @Test
    fun testDesktopExFatContainerIfPresent() {
        val hcFile = File("src/androidTest/assets/desktop_exfat.hc")
            .takeIf { it.exists() }
            ?: File("app/src/androidTest/assets/desktop_exfat.hc").takeIf { it.exists() }
            ?: return

        val tempCopy = Files.createTempFile("exfat_copy", ".hc").toFile()
        hcFile.copyTo(tempCopy, overwrite = true)
        val journalDir = Files.createTempDirectory("vp_exfat_journal").toFile()

        try {
            GuardedVeraCryptVolume.open(
                blockSource = FileChannelBlockSource(tempCopy, canWrite = true),
                password = "DesktopVera2026!".toCharArray(),
                pim = 20,
                journalDir = journalDir,
                preferredHash = null,
                preferredCipher = null,
                readOnlyShield = false
            ).use { vol ->
                val fs = VaultFileSystem.mount(vol)
                assertEquals(FileSystemKind.EXFAT, fs.fsKind)
                fs.createDirectory("/แฟ้ม_exFAT")
                fs.writeFile(
                    "/แฟ้ม_exFAT/ทดสอบ_exfat.txt",
                    "อ่านเขียน exFAT จาก VeraCrypt บนคอมพิวเตอร์สำเร็จ!".toByteArray(Charsets.UTF_8)
                )
                assertTrue(fs.inspectIntegrity().isHealthy)
            }

            GuardedVeraCryptVolume.open(
                blockSource = FileChannelBlockSource(tempCopy, canWrite = false),
                password = "DesktopVera2026!".toCharArray(),
                pim = 20,
                journalDir = journalDir,
                readOnlyShield = true
            ).use { vol ->
                val fs = VaultFileSystem.mount(vol)
                val expected = "อ่านเขียน exFAT จาก VeraCrypt บนคอมพิวเตอร์สำเร็จ!".toByteArray(Charsets.UTF_8)
                assertEquals(
                    String(expected, Charsets.UTF_8),
                    String(fs.readFile("/แฟ้ม_exFAT/ทดสอบ_exfat.txt"), Charsets.UTF_8)
                )
                fs.openFileReader("/แฟ้ม_exFAT/ทดสอบ_exfat.txt").use { reader ->
                    assertEquals(expected.size.toLong(), reader.sizeBytes)
                    val slice = ByteArray(16)
                    val read = reader.readAt(10L, slice, 0, 16)
                    assertEquals(16, read)
                    assertArrayEquals(expected.copyOfRange(10, 26), slice)
                }
            }
        } finally {
            tempCopy.delete()
        }
    }

    @Test
    fun testFatRandomAccessVideoStreamingReader() {
        val journalDir = Files.createTempDirectory("vp_stream_reader").toFile()
        val containerSize = 2L * 1024L * 1024L
        val rawBytes = ByteArray(containerSize.toInt())
        val fastIter = 1000

        GuardedVeraCryptVolume.createContainer(
            blockSource = InMemoryBlockSource(rawBytes, "mem://video_stream.hc"),
            totalContainerBytes = containerSize,
            password = "video-stream-pass".toCharArray(),
            overrideIterations = fastIter
        )

        val videoBytes = ByteArray(25_777) { idx -> ((idx * 37 + 11) and 0xFF).toByte() }
        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://video_stream.hc"),
            password = "video-stream-pass".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { vol ->
            val fs = VaultFileSystem.mount(vol)
            fs.writeFile("/clip_01.mp4", videoBytes)

            fs.openFileReader("/clip_01.mp4").use { reader ->
                assertEquals(videoBytes.size.toLong(), reader.sizeBytes)
                // Seek near end (simulating MP4 moov atom lookup!)
                val tail = ByteArray(500)
                assertEquals(500, reader.readAt(25_277L, tail, 0, 500))
                assertArrayEquals(videoBytes.copyOfRange(25_277, 25_777), tail)
                // Seek back across cluster boundary
                val mid = ByteArray(3333)
                assertEquals(3333, reader.readAt(1500L, mid, 0, 3333))
                assertArrayEquals(videoBytes.copyOfRange(1500, 4833), mid)
                // Read past EOF returns -1
                assertEquals(-1, reader.readAt(25_777L, tail, 0, 10))
            }
        }
    }

    @Test
    fun testMoveFilesAndSubdirectoriesAndRecursiveDelete() {
        val journalDir = Files.createTempDirectory("vp_move_delete_test").toFile()
        val containerSize = 2L * 1024L * 1024L
        val rawBytes = ByteArray(containerSize.toInt())
        val fastIter = 1000

        GuardedVeraCryptVolume.createContainer(
            blockSource = InMemoryBlockSource(rawBytes, "mem://move_test.hc"),
            totalContainerBytes = containerSize,
            password = "move-test-password".toCharArray(),
            overrideIterations = fastIter
        )

        val payloadA = ByteArray(4096) { (it * 19 + 7).toByte() }
        val payloadB = "ไฟล์ภาษาไทยในโฟลเดอร์ย่อย".toByteArray(Charsets.UTF_8)

        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://move_test.hc"),
            password = "move-test-password".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { vol ->
            val fs = VaultFileSystem.mount(vol)
            fs.createDirectory("/อัลบั้ม")
            fs.createDirectory("/คลังเก็บ")
            fs.writeFile("/photo_01.jpg", payloadA)
            fs.writeFile("/อัลบั้ม/โน้ตลับ.txt", payloadB)

            // Cannot move a folder into itself
            assertThrows(IOException::class.java) {
                fs.move("/อัลบั้ม", "/อัลบั้ม")
            }

            // Move both a root file and a non-empty subdirectory into /คลังเก็บ
            fs.move("/photo_01.jpg", "/คลังเก็บ")
            fs.move("/อัลบั้ม", "/คลังเก็บ")

            assertEquals(listOf("คลังเก็บ"), fs.listDirectory("/").map { it.name })
            assertArrayEquals(payloadA, fs.readFile("/คลังเก็บ/photo_01.jpg"))
            assertArrayEquals(payloadB, fs.readFile("/คลังเก็บ/อัลบั้ม/โน้ตลับ.txt"))

            // Move file back to root
            fs.move("/คลังเก็บ/photo_01.jpg", "/")
            assertArrayEquals(payloadA, fs.readFile("/photo_01.jpg"))
            assertTrue(fs.inspectIntegrity().isHealthy)

            // Recursively delete non-empty folder tree /คลังเก็บ
            fs.deleteRecursive("/คลังเก็บ")
            assertEquals(listOf("photo_01.jpg"), fs.listDirectory("/").map { it.name })
            val finalHealth = fs.inspectIntegrity()
            assertTrue(finalHealth.isHealthy)
            assertEquals(1, finalHealth.totalFiles)
            assertEquals(0, finalHealth.totalDirectories)
        }
    }

    @Test
    fun testBulkHardwareAesXtsAndCoalescedFatRead() {
        val keys = ByteArray(64) { idx -> ((idx * 17 + 13) and 0xFF).toByte() }
        val original = ByteArray(128 * 512) { idx -> ((idx * 31 + 5) and 0xFF).toByte() }
        val bulkBuf = original.copyOf()
        val perSectorBuf = original.copyOf()

        XtsEngine(VeraCryptCipher.AES_256, keys).use { xts ->
            // Bulk encrypt all 128 sectors in one call
            xts.encryptBuffer(bulkBuf, 0, bulkBuf.size, startDataUnitNo = 1024L)
            // Sector-by-sector encrypt
            for (s in 0 until 128) {
                xts.encryptBuffer(perSectorBuf, s * 512, 512, startDataUnitNo = 1024L + s)
            }
            assertArrayEquals("Bulk AES-XTS must match sector-by-sector bit-for-bit", perSectorBuf, bulkBuf)

            xts.decryptBuffer(bulkBuf, 0, bulkBuf.size, startDataUnitNo = 1024L)
            assertArrayEquals(original, bulkBuf)
        }

        // Verify coalesced multi-cluster readFile + 64KB read-ahead openFileReader on 300 KB file
        val journalDir = Files.createTempDirectory("vp_coalesce_test").toFile()
        val containerSize = 4L * 1024L * 1024L
        val rawBytes = ByteArray(containerSize.toInt())
        val fastIter = 1000
        GuardedVeraCryptVolume.createContainer(
            blockSource = InMemoryBlockSource(rawBytes, "mem://coalesce.hc"),
            totalContainerBytes = containerSize,
            password = "fast-thumb-pass".toCharArray(),
            overrideIterations = fastIter
        )
        val bigPhoto = ByteArray(310_000) { idx -> ((idx * 23 + 7) and 0xFF).toByte() }
        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://coalesce.hc"),
            password = "fast-thumb-pass".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { vol ->
            val fs = VaultFileSystem.mount(vol)
            fs.writeFile("/large_photo.jpg", bigPhoto)
            assertArrayEquals(bigPhoto, fs.readFile("/large_photo.jpg"))

            fs.openFileReader("/large_photo.jpg").use { reader ->
                val head64k = ByteArray(65_536)
                assertEquals(65_536, reader.readAt(0L, head64k, 0, head64k.size))
                assertArrayEquals(bigPhoto.copyOfRange(0, 65_536), head64k)

                val crossWindow = ByteArray(80_000)
                assertEquals(80_000, reader.readAt(100_000L, crossWindow, 0, crossWindow.size))
                assertArrayEquals(bigPhoto.copyOfRange(100_000, 180_000), crossWindow)
            }
        }
    }

    @Test
    fun testAtomicRenameFileAndFolderPreservesContentAndIntegrity() {
        val journalDir = Files.createTempDirectory("vp_rename_test").toFile()
        val containerSize = 4L * 1024L * 1024L
        val rawBytes = ByteArray(containerSize.toInt())
        val fastIter = 1000
        GuardedVeraCryptVolume.createContainer(
            blockSource = InMemoryBlockSource(rawBytes, "mem://rename.hc"),
            totalContainerBytes = containerSize,
            password = "rename-pass".toCharArray(),
            overrideIterations = fastIter
        )
        val payload = "ข้อมูลทดสอบการเปลี่ยนชื่อไฟล์แบบ Atomic 100%".toByteArray(Charsets.UTF_8)
        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://rename.hc"),
            password = "rename-pass".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { vol ->
            val fs = VaultFileSystem.mount(vol)
            fs.createDirectory("/docs")
            fs.writeFile("/docs/old_name.txt", payload)

            // 1. Rename file to Thai Unicode name
            fs.rename("/docs/old_name.txt", "เอกสารสำคัญ.txt")
            assertArrayEquals(payload, fs.readFile("/docs/เอกสารสำคัญ.txt"))

            // 2. Case-only rename on folder
            fs.rename("/docs", "DOCS")
            assertArrayEquals(payload, fs.readFile("/DOCS/เอกสารสำคัญ.txt"))

            // 3. Rename non-empty folder to Thai name
            fs.rename("/DOCS", "คลังเอกสาร")
            assertArrayEquals(payload, fs.readFile("/คลังเอกสาร/เอกสารสำคัญ.txt"))

            val report = fs.inspectIntegrity()
            assertTrue("Container FAT must stay 100% healthy after renames", report.isHealthy)
            assertEquals(1, report.totalFiles)
            assertEquals(1, report.totalDirectories)
        }
    }

    @Test
    fun testPreservesOriginalCreatedAndModifiedTimestampsAcrossOperations() {
        val journalDir = Files.createTempDirectory("vp_ts_test").toFile()
        val containerSize = 4L * 1024L * 1024L
        val rawBytes = ByteArray(containerSize.toInt())
        val fastIter = 1000
        GuardedVeraCryptVolume.createContainer(
            blockSource = InMemoryBlockSource(rawBytes, "mem://timestamps.hc"),
            totalContainerBytes = containerSize,
            password = "ts-pass".toCharArray(),
            overrideIterations = fastIter
        )
        val cal = java.util.Calendar.getInstance()
        cal.set(2022, java.util.Calendar.MAY, 14, 9, 22, 10)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val originalCreatedMs = cal.timeInMillis

        cal.set(2024, java.util.Calendar.NOVEMBER, 28, 18, 44, 36)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val originalModifiedMs = cal.timeInMillis

        val payload = "photo-with-historical-dates".toByteArray(Charsets.UTF_8)

        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://timestamps.hc"),
            password = "ts-pass".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { vol ->
            val fs = VaultFileSystem.mount(vol)
            fs.createDirectory("/archive")
            fs.writeFile(
                path = "/vacation_2022.jpg",
                content = payload,
                lastModifiedEpochMs = originalModifiedMs,
                createdEpochMs = originalCreatedMs
            )

            // Verify preserved immediately after write
            val written = fs.listDirectory("/").first { it.name == "vacation_2022.jpg" }
            assertTrue(
                "Created timestamp should match within DOS 2s precision (expected=$originalCreatedMs actual=${written.createdEpochMs})",
                kotlin.math.abs(written.createdEpochMs - originalCreatedMs) <= 2000L
            )
            assertTrue(
                "Modified timestamp should match within DOS 2s precision (expected=$originalModifiedMs actual=${written.lastModifiedEpochMs})",
                kotlin.math.abs(written.lastModifiedEpochMs - originalModifiedMs) <= 2000L
            )

            // Verify preserved after rename
            fs.rename("/vacation_2022.jpg", "ทริปทะเล_2022.jpg")
            val renamed = fs.listDirectory("/").first { it.name == "ทริปทะเล_2022.jpg" }
            assertTrue(kotlin.math.abs(renamed.createdEpochMs - originalCreatedMs) <= 2000L)
            assertTrue(kotlin.math.abs(renamed.lastModifiedEpochMs - originalModifiedMs) <= 2000L)

            // Verify preserved after move to another folder
            fs.move("/ทริปทะเล_2022.jpg", "/archive")
            val moved = fs.listDirectory("/archive").first { it.name == "ทริปทะเล_2022.jpg" }
            assertTrue(kotlin.math.abs(moved.createdEpochMs - originalCreatedMs) <= 2000L)
            assertTrue(kotlin.math.abs(moved.lastModifiedEpochMs - originalModifiedMs) <= 2000L)
            assertArrayEquals(payload, fs.readFile("/archive/ทริปทะเล_2022.jpg"))
        }
    }

    @Test
    fun testStagedContainerSecureWipeAndDeleteOnClose() {
        val tempDir = Files.createTempDirectory("vp_staged_wipe_test").toFile()
        val stagedFile = File(tempDir, "ro_deadbeef.hc")
        val dummyData = ByteArray(128 * 1024) { idx -> ((idx * 19 + 3) and 0xFF).toByte() }
        stagedFile.writeBytes(dummyData)
        assertTrue(stagedFile.exists())

        val source = com.titipong.verapocket.guard.FileChannelBlockSource(
            file = stagedFile,
            canWrite = false,
            sourceId = "content://cloud/mock.hc",
            deleteAndWipeOnClose = true
        )
        val probe = ByteArray(64)
        source.readFully(0L, probe)
        assertArrayEquals(dummyData.copyOfRange(0, 64), probe)

        source.close()
        assertFalse("Staged container must be securely wiped and deleted on close()", stagedFile.exists())
        tempDir.deleteRecursively()
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}

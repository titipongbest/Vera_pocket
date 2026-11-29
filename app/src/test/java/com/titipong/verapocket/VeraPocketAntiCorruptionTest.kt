package com.titipong.verapocket

import com.titipong.verapocket.crypto.KeyfileProcessor
import com.titipong.verapocket.crypto.VeraCryptCipher
import com.titipong.verapocket.crypto.VeraCryptHash
import com.titipong.verapocket.crypto.XtsEngine
import com.titipong.verapocket.fs.FatFileSystem
import com.titipong.verapocket.fs.FatType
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
import java.io.IOException
import java.nio.file.Files

class VeraPocketAntiCorruptionTest {

    /**
     * IEEE P1619-2007 / NIST XTS-AES-256 roundtrip & multi-cipher verification across multiple 512-byte data units.
     */
    @Test
    fun testXtsCiphersMultiSectorRoundtrip() {
        for (cipher in VeraCryptCipher.entries) {
            val keys = ByteArray(64) { idx -> (idx * 7 + 3).toByte() }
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

    /**
     * Verifies exact byte-for-byte match against OpenSSL AES-256-XTS at DataUnitNo = 256 (offset 131072).
     */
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

    /**
     * Verifies VeraCrypt Keyfile Pool mixing is order-independent (commutative modular byte addition).
     */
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

    /**
     * Full end-to-end test: Create VeraCrypt container -> Mount Read-Only Shield -> Switch to Safe Write ->
     * Create Thai-named folders & UTF-8 files -> Re-mount & verify integrity.
     */
    @Test
    fun testCreateMountThaiFilesAndReadOnlyShield() {
        val journalDir = Files.createTempDirectory("vp_journal_test1").toFile()
        val containerSize = 2L * 1024L * 1024L // 2 MiB container
        val rawBytes = ByteArray(containerSize.toInt())
        val blockSource = InMemoryBlockSource(rawBytes, "mem://thai_vault.hc")
        val fastIterations = 1000 // Fast PBKDF2 for unit test speed

        GuardedVeraCryptVolume.createContainer(
            blockSource = blockSource,
            totalContainerBytes = containerSize,
            password = "correct-horse-battery".toCharArray(),
            cipher = VeraCryptCipher.AES_256,
            hash = VeraCryptHash.SHA_512,
            overrideIterations = fastIterations
        )

        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://thai_vault.hc"),
            password = "correct-horse-battery".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = true,
            overrideIterations = fastIterations
        ).use { volume ->
            val fs = FatFileSystem.mount(volume)
            assertEquals(FatType.FAT12, fs.fatType)

            // Layer 1: Read-Only Shield MUST block writes by default
            assertThrows(ReadOnlyShieldException::class.java) {
                fs.writeFile("/blocked.txt", "nope".toByteArray())
            }

            // Enable Safe Write mode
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

        // Re-open fresh session and verify files persisted accurately
        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://thai_vault.hc"),
            password = "correct-horse-battery".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = true,
            overrideIterations = fastIterations
        ).use { volume ->
            val fs = FatFileSystem.mount(volume)
            val rootItems = fs.listDirectory("/")
            assertEquals(2, rootItems.size)
            val subItems = fs.listDirectory("/เอกสารลับ")
            assertEquals(1, subItems.size)
            assertEquals("บันทึก_2026.txt", subItems[0].name)
            val text = String(fs.readFile("/เอกสารลับ/บันทึก_2026.txt"), Charsets.UTF_8)
            assertEquals("ข้อมูลสำคัญภาษาไทย ปลอดภัย 100% ใน VeraPocket!", text)
        }
    }

    /**
     * Anti-Corruption Test: Simulates power loss / USB OTG disconnect mid-write!
     * Proves that `.vpjournal` captures pre-image ciphertext and atomically rolls back
     * half-written sectors so the container & existing files suffer ZERO corruption.
     */
    @Test
    fun testMidWritePowerLossAndAtomicJournalRollback() {
        val journalDir = Files.createTempDirectory("vp_journal_crash").toFile()
        val containerSize = 4L * 1024L * 1024L // 4 MiB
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

        // Write baseline important file
        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, sourceId),
            password = "usb-safe-password".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { vol ->
            val fs = FatFileSystem.mount(vol)
            fs.writeFile("/baseline_contract.txt", "DO NOT CORRUPT THIS CONTRACT".toByteArray())
        }

        val cleanSnapshotBeforeCrash = rawBytes.copyOf()

        // Inject hardware failure after writing just 3 sectors of a multi-sector transaction!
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
            val fs = FatFileSystem.mount(vol)
            assertThrows(IOException::class.java) {
                // Writes ~20 sectors -> crashes after sector #3!
                fs.writeFile("/interrupted_large.bin", ByteArray(8192) { 0x42 })
            }
        }

        // Confirm container bytes were partially mutated by the mid-write USB disconnect
        assertFalse(rawBytes.contentEquals(cleanSnapshotBeforeCrash))

        // Confirm WriteAheadJournal detected and preserved the uncommitted transaction
        val pending = WriteAheadJournal.inspectPendingJournal(journalDir, sourceId)
        assertNotNull("Expected prepared rollback journal after mid-write crash", pending)

        // Execute pre-unlock atomic rollback (just like tapping 'Rollback' on the Home screen!)
        val restoredSectors = WriteAheadJournal.rollback(
            pending!!.journalFile,
            InMemoryBlockSource(rawBytes, sourceId, canWrite = true)
        )
        assertTrue(restoredSectors > 3)
        assertNull(WriteAheadJournal.inspectPendingJournal(journalDir, sourceId))

        // Container must be BIT-FOR-BIT identical to its clean pre-crash snapshot!
        assertArrayEquals(cleanSnapshotBeforeCrash, rawBytes)

        // Verify volume mounts cleanly and baseline contract is 100% intact
        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, sourceId),
            password = "usb-safe-password".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = true,
            overrideIterations = fastIter
        ).use { vol ->
            val fs = FatFileSystem.mount(vol)
            assertTrue(fs.inspectIntegrity().isHealthy)
            assertEquals(
                "DO NOT CORRUPT THIS CONTRACT",
                String(fs.readFile("/baseline_contract.txt"))
            )
        }
    }

    /**
     * Anti-Corruption Test: Primary Header wiped/corrupted -> Automatic Embedded Backup Header Rescue ->
     * 1-Tap Repair Both Headers -> Clean remount from Primary Header!
     */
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
            FatFileSystem.mount(vol).writeFile("/secret_key.txt", "MASTER_SEED_XYZ".toByteArray())
        }

        // Destroy Primary Header at bytes 0..1023 (simulating bad sector 0 or partial overwrite)
        for (i in 0 until 1024) {
            rawBytes[i] = 0xFF.toByte()
        }

        // Open container: should automatically rescue via Embedded Backup Header at S - 131072!
        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://header_test.hc"),
            password = "rescue-me-999".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = false,
            overrideIterations = fastIter
        ).use { rescuedVol ->
            assertTrue(rescuedVol.openedViaBackupHeader)
            assertFalse(rescuedVol.getShieldStatus().primaryHeaderValid)
            assertTrue(rescuedVol.getShieldStatus().embeddedBackupHeaderValid)

            val fs = FatFileSystem.mount(rescuedVol)
            assertEquals("MASTER_SEED_XYZ", String(fs.readFile("/secret_key.txt")))

            // Repair Primary & Backup headers with fresh CSPRNG salts
            rescuedVol.repairBothVolumeHeaders("rescue-me-999".toCharArray())
            assertTrue(rescuedVol.getShieldStatus().primaryHeaderValid)
        }

        // Re-open again: Primary Header must now work directly without fallback!
        GuardedVeraCryptVolume.open(
            blockSource = InMemoryBlockSource(rawBytes, "mem://header_test.hc"),
            password = "rescue-me-999".toCharArray(),
            journalDir = journalDir,
            readOnlyShield = true,
            overrideIterations = fastIter
        ).use { repairedVol ->
            assertFalse(repairedVol.openedViaBackupHeader)
            assertTrue(repairedVol.getShieldStatus().primaryHeaderValid)
            val fs = FatFileSystem.mount(repairedVol)
            assertEquals("MASTER_SEED_XYZ", String(fs.readFile("/secret_key.txt")))
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}

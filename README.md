# VeraPocket 🛡️

แอปพลิเคชัน Android (Kotlin + Jetpack Compose) สำหรับเปิด สร้าง และจัดการไฟล์คอนเทนเนอร์ **VeraCrypt (`.hc` / `.vc`)** บนมือถือโดย **ไม่ต้องรูทเครื่อง (No-Root)** ออกแบบมาเพื่อแก้ปัญหาคอนเทนเนอร์พังขณะใช้งานกับมือถือหรือแฟลชไดรฟ์ USB OTG โดยเฉพาะ

---

## จุดเด่นหลัก (Key Highlights)

1. **ระบบกัน Container พัง 5 ชั้น (5-Layer Anti-Corruption Engine)**
   - **Layer 1 — Read-Only Shield Default:** ทุกครั้งที่ปลดล็อกคอนเทนเนอร์ แอปจะเริ่มต้นในโหมดอ่านอย่างเดียวเสมอ ป้องกันการเผลอเขียนทับหรือไฟกระชาก 100% จนกว่าผู้ใช้จะกดสลับเป็นโหมด `Safe Write`
   - **Layer 2 — Atomic Pre-Image Rollback Journal (`.vpjournal`):** ก่อนเขียนแก้ไขเซกเตอร์ใดๆ ในไฟล์ `.hc` แอปจะสำรองเซกเตอร์เข้ารหัสต้นฉบับพร้อมค่า `CRC-32` ลงไฟล์ `.vpjournal` และสั่ง `fsync` ลงดิสก์ก่อนเสมอ หากแอปถูกปิด แบตหมด หรือสาย USB OTG หลุดกลางคัน สามารถกดปุ่ม **Rollback** เพื่อย้อนคืนเซกเตอร์เดิมแบบ Bit-for-bit ได้ทันที (ทำได้แม้ยังไม่ปลดล็อกรหัสผ่าน!)
   - **Layer 3 — Ordered Write + Hardware `fsync` + Read-Back Verify:** จัดลำดับการเขียนจาก `Data Clusters -> FAT2 (Mirror) -> FAT1 (Primary) -> Directory Entry` ตามด้วย `FileChannel.force(true)` + `FileDescriptor.sync()` และอ่านกลับมาเช็กค่า `CRC-32` ซ้ำทุกครั้งก่อนปิดธุรกรรม
   - **Layer 4 — Dual-Header Auto-Rescue & Self-Repair:** यदि `Primary Header` (Offset `0`) เสียหาย แอปจะสลับไปอ่าน **Embedded Backup Header** (`Offset S - 131072`) เพื่อกู้ชีพข้อมูลให้อัตโนมัติ พร้อมปุ่มซ่อมแซมทั้งสอง Header ด้วย Salt ใหม่ตามมาตรฐาน VeraCrypt และส่งออกไฟล์สำรอง `.vcbak` (128 KB)
   - **Layer 5 — Foreground Service & Hardware Event Guard:** รัน Foreground Service ป้องกัน Android สั่งฆ่าโปรเซสขณะเขียนไฟล์ พร้อมล็อกและล้างกุญแจใน RAM (`Zeroize`) ทันทีเมื่อหน้าจอดับหรือถอดสาย USB OTG

2. **มาตรฐาน VeraCrypt Volume Format v5 แท้**
   - **XTS Block Ciphers (IEEE P1619):** `AES-256`, `Serpent-256`, `Twofish-256`
   - **PBKDF2-HMAC KDF:** `SHA-512`, `SHA-256`, `BLAKE2s-256`, `Whirlpool`
   - รองรับค่า **PIM (Personal Iterations Multiplier)**, **Keyfiles** (64-byte CRC-32 Pool), **Hidden Volume** และ **Hidden Volume Write Protection**
   - ระบบไฟล์ User-space **FAT12 / FAT16 / FAT32** ในตัว รองรับชื่อไฟล์ยาวภาษาไทย (**VFAT UTF-16LE**)

3. **ความเป็นส่วนตัวสูงสุด (Zero-Trust Architecture)**
   - **ไม่มีสิทธิ์ `android.permission.INTERNET`** ใน `AndroidManifest.xml` ทำงานออฟไลน์ 100%
   - **Zero Plaintext on Disk:** ดูรูปภาพ อ่าน/แก้ไขไฟล์ข้อความ และสตรีมไฟล์ผ่าน Android `DocumentsProvider` (SAF Pipe) ใน RAM โดยไม่สร้างไฟล์ชั่วคราวที่ไม่เข้ารหัสลงพื้นที่เก็บข้อมูลของเครื่อง
   - รองรับ `FLAG_SECURE` ป้องกันการแคปหน้าจอและซ่อนพรีวิวในหน้าสลับแอป

---

## การคอมไพล์และทดสอบ (Build & Test)

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug assembleRelease
```

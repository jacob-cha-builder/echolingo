package com.jacob.echolingo.update

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Applies streaming ELPATCH1 binary delta patches to the currently installed APK
 * (`context.applicationInfo.sourceDir`) to reconstruct a byte-for-byte identical signed APK
 * with full SHA-256 verification and minimal (~2 MB) RAM usage.
 */
object ApkPatcher {
    private val MAGIC = "ELPATCH1".toByteArray(Charsets.US_ASCII)
    private const val OP_END = 0
    private const val OP_COPY = 1
    private const val OP_DATA = 2

    fun applyPatch(
        oldApk: File,
        patchFile: File,
        outputApk: File,
        onProgress: (Float) -> Unit = {},
    ) {
        if (!oldApk.isFile || !oldApk.canRead()) {
            throw IOException("설치된 기존 APK를 읽을 수 없습니다")
        }
        val part = File(outputApk.path + ".patchpart")
        try {
            DataInputStream(GZIPInputStream(BufferedInputStream(FileInputStream(patchFile), 65_536))).use { input ->
                val magic = ByteArray(8)
                input.readFully(magic)
                if (!magic.contentEquals(MAGIC)) throw IOException("잘못된 패치 파일 형식")

                val expectedOldSize = input.readLong()
                val expectedNewSize = input.readLong()
                val expectedOldSha = ByteArray(32).also { input.readFully(it) }
                val expectedNewSha = ByteArray(32).also { input.readFully(it) }

                if (oldApk.length() != expectedOldSize) {
                    throw IOException("기존 앱 크기 불일치 (풀 APK로 전환)")
                }
                val actualOldSha = sha256(oldApk)
                if (!actualOldSha.contentEquals(expectedOldSha)) {
                    throw IOException("기존 앱 해시 불일치 (풀 APK로 전환)")
                }

                val newDigest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(65_536)
                var written = 0L
                var lastReport = 0L

                RandomAccessFile(oldApk, "r").use { oldRaf ->
                    BufferedOutputStream(FileOutputStream(part), 65_536).use { out ->
                        while (true) {
                            val op = input.read()
                            if (op < 0 || op == OP_END) break
                            when (op) {
                                OP_COPY -> {
                                    val offset = input.readLong()
                                    val length = input.readInt().toLong() and 0xFFFF_FFFFL
                                    if (offset < 0 || offset + length > expectedOldSize) {
                                        throw IOException("패치 복사 범위 오류")
                                    }
                                    oldRaf.seek(offset)
                                    var rem = length
                                    while (rem > 0) {
                                        val chunk = minOf(rem, buf.size.toLong()).toInt()
                                        oldRaf.readFully(buf, 0, chunk)
                                        out.write(buf, 0, chunk)
                                        newDigest.update(buf, 0, chunk)
                                        rem -= chunk
                                        written += chunk
                                    }
                                }
                                OP_DATA -> {
                                    var rem = input.readInt().toLong() and 0xFFFF_FFFFL
                                    while (rem > 0) {
                                        val chunk = minOf(rem, buf.size.toLong()).toInt()
                                        input.readFully(buf, 0, chunk)
                                        out.write(buf, 0, chunk)
                                        newDigest.update(buf, 0, chunk)
                                        rem -= chunk
                                        written += chunk
                                    }
                                }
                                else -> throw IOException("알 수 없는 패치 명령: $op")
                            }
                            if (expectedNewSize > 0 && written - lastReport >= 512_000L) {
                                lastReport = written
                                onProgress((written.toFloat() / expectedNewSize).coerceIn(0f, 1f))
                            }
                        }
                        out.flush()
                    }
                }

                if (written != expectedNewSize) {
                    throw IOException("복원된 APK 크기 불일치 ($written != $expectedNewSize)")
                }
                val actualNewSha = newDigest.digest()
                if (!actualNewSha.contentEquals(expectedNewSha)) {
                    throw IOException("복원된 APK 무결성(SHA-256) 검증 실패")
                }
            }

            if (outputApk.exists() && !outputApk.delete()) {
                throw IOException("기존 임시 APK 삭제 실패")
            }
            if (!part.renameTo(outputApk)) {
                throw IOException("복원된 APK 이동 실패")
            }
            onProgress(1f)
        } catch (e: EOFException) {
            throw IOException("패치 파일이 손상되었습니다", e)
        } finally {
            if (part.exists()) part.delete()
        }
    }

    private fun sha256(file: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65_536)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest()
    }
}

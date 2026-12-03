package com.game777.member.security

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * 工作量證明：找出 n 使 SHA256("$nonce:$n") 的前導 0 bit 數 >= difficulty。
 * 正常使用者只需不到一秒；機器人大量嘗試時成本會隨難度指數成長。
 */
object PowSolver {
    suspend fun solve(nonce: String, difficulty: Int): String = withContext(Dispatchers.Default) {
        val md = MessageDigest.getInstance("SHA-256")
        val prefix = "$nonce:".toByteArray()
        var n = 0L
        while (true) {
            if (n and 0xFFF == 0L) ensureActive()
            md.update(prefix)
            md.update(n.toString().toByteArray())
            if (leadingZeroBits(md.digest()) >= difficulty) return@withContext n.toString()
            n++
        }
        @Suppress("UNREACHABLE_CODE")
        ""
    }

    private fun leadingZeroBits(b: ByteArray): Int {
        var count = 0
        for (x in b) {
            val v = x.toInt() and 0xFF
            if (v == 0) {
                count += 8
                continue
            }
            count += Integer.numberOfLeadingZeros(v) - 24
            break
        }
        return count
    }
}

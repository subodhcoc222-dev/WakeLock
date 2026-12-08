package com.anekar.wakelock.auth

import android.content.Context
import android.provider.Settings
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object TotpVerifier {

    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private const val PERIOD_SECONDS = 30L
    private const val DIGITS_MODULO = 1_000_000

    sealed class VerifyResult {
        data class Success(val matchedStep: Long) : VerifyResult()
        object AutoTimeDisabled : VerifyResult()
        data class RateLimited(val remainingMillis: Long) : VerifyResult()
        object ReplayRejected : VerifyResult()
        data class InvalidCode(val attemptsLeft: Int) : VerifyResult()
    }

    fun currentTimeStep(epochMillis: Long = System.currentTimeMillis()): Long {
        return Math.floorDiv(epochMillis / 1000L, PERIOD_SECONDS)
    }

    fun isAutomaticNetworkTimeEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AUTO_TIME, 0) == 1
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Encodes 20 random bytes (160-bit) into 32 canonical uppercase RFC-4648 Base32 chars (no '=' padding).
     */
    fun encodeBase32(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size * 8 + 4) / 5)
        var buffer = 0
        var bitsLeft = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bitsLeft += 8
            while (bitsLeft >= 5) {
                bitsLeft -= 5
                val idx = (buffer ushr bitsLeft) and 0x1F
                sb.append(BASE32_ALPHABET[idx])
            }
        }
        if (bitsLeft > 0) {
            val idx = (buffer shl (5 - bitsLeft)) and 0x1F
            sb.append(BASE32_ALPHABET[idx])
        }
        return sb.toString()
    }

    /**
     * Exact provisioning QR URI expected by SENTINEL KEY's Card 2 scanner.
     */
    fun buildProvisioningUri(raw20ByteSecret: ByteArray): String {
        require(raw20ByteSecret.size == 20) { "WakeLock secret must be exactly 20 bytes" }
        val base32 = encodeBase32(raw20ByteSecret)
        return "otpauth://totp/WakeLock:Master?secret=$base32&issuer=WakeLock"
    }

    /**
     * RFC-6238 TOTP (HMAC-SHA1, 6 digits zero-padded, 30-second step).
     */
    fun generateTotpForStep(raw20ByteSecret: ByteArray, timeStep: Long): String {
        val counterBytes = ByteBuffer.allocate(8).putLong(timeStep).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(raw20ByteSecret, "HmacSHA1"))
        val hash = mac.doFinal(counterBytes)

        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
                ((hash[offset + 1].toInt() and 0xFF) shl 16) or
                ((hash[offset + 2].toInt() and 0xFF) shl 8) or
                (hash[offset + 3].toInt() and 0xFF)

        val otp = binary % DIGITS_MODULO
        return String.format(java.util.Locale.US, "%06d", otp)
    }

    /**
     * Constant-time string equality to prevent timing side-channels.
     */
    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    /**
     * Verifies a 6-digit TOTP code with:
     * 1. Automatic Network Time check (anti-time-travel)
     * 2. 5-attempt / 60s brute-force lockout (when applyRateLimit = true)
     * 3. Constant-time comparison across curStep, curStep - 1, curStep + 1
     * 4. Strict replay rejection (step <= lastUsedTotpStep) when enforceReplayProtection = true
     */
    fun verifyCode(
        context: Context,
        raw20ByteSecret: ByteArray,
        enteredCode: String,
        enforceReplayProtection: Boolean = true,
        applyRateLimit: Boolean = true
    ): VerifyResult {
        if (!isAutomaticNetworkTimeEnabled(context)) {
            return VerifyResult.AutoTimeDisabled
        }

        if (applyRateLimit) {
            val lockoutMs = WakeLockKeyStore.getLockoutRemainingMillis(context)
            if (lockoutMs > 0L) {
                return VerifyResult.RateLimited(lockoutMs)
            }
        }

        val cleanCode = enteredCode.trim()
        if (cleanCode.length != 6 || !cleanCode.all { it.isDigit() }) {
            return if (applyRateLimit) {
                val (left, lockedMs) = WakeLockKeyStore.recordFailedAttempt(context)
                if (lockedMs > 0L) VerifyResult.RateLimited(lockedMs) else VerifyResult.InvalidCode(left)
            } else {
                VerifyResult.InvalidCode(WakeLockKeyStore.MAX_FAILED_ATTEMPTS)
            }
        }

        val curStep = currentTimeStep()
        val lastUsedStep = if (enforceReplayProtection) WakeLockKeyStore.getLastUsedStep(context) else -1L
        val candidateSteps = longArrayOf(curStep, curStep - 1L, curStep + 1L)

        var matchedStep = -1L
        var matchedStaleReplay = false

        for (step in candidateSteps) {
            val expected = generateTotpForStep(raw20ByteSecret, step)
            if (constantTimeEquals(cleanCode, expected)) {
                if (enforceReplayProtection && step <= lastUsedStep) {
                    matchedStaleReplay = true
                } else if (matchedStep == -1L) {
                    matchedStep = step
                }
            }
        }

        if (matchedStep != -1L) {
            if (enforceReplayProtection) {
                WakeLockKeyStore.recordSuccessfulVerification(context, matchedStep)
            }
            return VerifyResult.Success(matchedStep)
        }

        if (matchedStaleReplay) {
            return VerifyResult.ReplayRejected
        }

        return if (applyRateLimit) {
            val (left, lockedMs) = WakeLockKeyStore.recordFailedAttempt(context)
            if (lockedMs > 0L) VerifyResult.RateLimited(lockedMs) else VerifyResult.InvalidCode(left)
        } else {
            VerifyResult.InvalidCode(WakeLockKeyStore.MAX_FAILED_ATTEMPTS)
        }
    }

    /**
     * Exact 12-Byte BLE Proximity Service Data Payload matching SENTINEL KEY byte-for-byte.
     */
    fun buildWakeLockBlePayload(
        raw20ByteSecret: ByteArray,
        epochMillis: Long = System.currentTimeMillis()
    ): ByteArray {
        require(raw20ByteSecret.size == 20) { "WakeLock secret must be exactly 20 bytes" }
        val timeStep = Math.floorDiv(epochMillis / 1000L, 30L)
        val message = "WL_PROX_V1:$timeStep".toByteArray(Charsets.UTF_8)

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(raw20ByteSecret, "HmacSHA256"))
        val tag8 = mac.doFinal(message).copyOf(8)

        return ByteArray(12).apply {
            this[0] = 0x57 // 'W'
            this[1] = 0x4C // 'L'
            this[2] = 0x01 // Protocol v1
            this[3] = 0x00 // Reserved
            System.arraycopy(tag8, 0, this, 4, 8)
        }
    }
}

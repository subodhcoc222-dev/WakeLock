package com.anekar.wakelock.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object WakeLockKeyStore {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "WAKELOCK_GLOBAL_TOTP_AES_V1"
    private const val PREFS_NAME = "wakelock_prefs"

    private const val KEY_SECRET_CT = "totp_secret_ct_v1"
    private const val KEY_SECRET_IV = "totp_secret_iv_v1"
    private const val KEY_TOTP_LOCKED = "totp_permanently_locked_v1"
    private const val KEY_LAST_USED_STEP = "totp_last_used_step_v1"
    private const val KEY_FAILED_ATTEMPTS = "totp_failed_attempts_v1"
    private const val KEY_LOCKOUT_UNTIL_MS = "totp_lockout_until_ms_v1"

    const val MAX_FAILED_ATTEMPTS = 5
    const val LOCKOUT_DURATION_MS = 60_000L

    fun isTotpLocked(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_TOTP_LOCKED, false) && getLockedSecret(context) != null
    }

    fun generateRandomSecret20Bytes(): ByteArray {
        val bytes = ByteArray(20)
        SecureRandom().nextBytes(bytes)
        return bytes
    }

    /**
     * Used during One-Time First Setup (before totpLocked == true).
     * Persists a single encrypted pending 20-byte secret so closing/reopening setup keeps the same QR
     * until permanently finalized and burned.
     */
    fun getOrCreatePendingSetupSecret(context: Context): ByteArray {
        val existing = loadSecretInternal(context)
        if (existing != null && existing.size == 20) {
            return existing
        }
        val fresh = generateRandomSecret20Bytes()
        saveSecretEncrypted(context, fresh)
        return fresh
    }

    /**
     * Returns the permanently locked 20-byte global TOTP secret, or null if not yet paired.
     */
    fun getLockedSecret(context: Context): ByteArray? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_TOTP_LOCKED, false)) return null
        val secret = loadSecretInternal(context)
        return if (secret != null && secret.size == 20) secret else null
    }

    /**
     * Finalizes first-time setup or Safe Re-Pairing:
     * Encrypts and commits the 20-byte secret, permanently locks TOTP, burns Setup QR,
     * and records the verification step so that code cannot be replayed.
     */
    fun finalizeAndLockSecret(
        context: Context,
        raw20ByteSecret: ByteArray,
        verifiedStep: Long
    ) {
        require(raw20ByteSecret.size == 20) { "WakeLock secret must be exactly 20 bytes" }
        saveSecretEncrypted(context, raw20ByteSecret)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_TOTP_LOCKED, true)
            .putLong(KEY_LAST_USED_STEP, verifiedStep)
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
            .commit()
    }

    fun getLastUsedStep(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getLong(KEY_LAST_USED_STEP, -1L)
    }

    fun recordSuccessfulVerification(context: Context, matchedStep: Long) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putLong(KEY_LAST_USED_STEP, matchedStep)
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .putLong(KEY_LOCKOUT_UNTIL_MS, 0L)
            .commit()
    }

    fun getLockoutRemainingMillis(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val until = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        val remaining = until - System.currentTimeMillis()
        return if (remaining > 0L) remaining else 0L
    }

    /**
     * Records a wrong 6-digit attempt. After 5 consecutive wrong codes, locks input for 60s.
     * Returns Pair(remainingAttemptsBeforeLockout, lockoutRemainingMsIfTriggered).
     */
    fun recordFailedAttempt(context: Context): Pair<Int, Long> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val existingUntil = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        if (existingUntil > now) {
            return Pair(0, existingUntil - now)
        }

        val attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        return if (attempts >= MAX_FAILED_ATTEMPTS) {
            val newUntil = now + LOCKOUT_DURATION_MS
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, 0)
                .putLong(KEY_LOCKOUT_UNTIL_MS, newUntil)
                .commit()
            Pair(0, LOCKOUT_DURATION_MS)
        } else {
            prefs.edit()
                .putInt(KEY_FAILED_ATTEMPTS, attempts)
                .commit()
            Pair(MAX_FAILED_ATTEMPTS - attempts, 0L)
        }
    }

    private fun getOrCreateAesKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun saveSecretEncrypted(context: Context, rawSecret: ByteArray) {
        val key = getOrCreateAesKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val ciphertext = cipher.doFinal(rawSecret)
        val iv = cipher.iv

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_SECRET_CT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .putString(KEY_SECRET_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .commit()
    }

    private fun loadSecretInternal(context: Context): ByteArray? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ctB64 = prefs.getString(KEY_SECRET_CT, null) ?: return null
        val ivB64 = prefs.getString(KEY_SECRET_IV, null) ?: return null
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey ?: return null
            val ciphertext = Base64.decode(ctB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(ciphertext)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}

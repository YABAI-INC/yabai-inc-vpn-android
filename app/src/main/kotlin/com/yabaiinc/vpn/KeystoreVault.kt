package com.yabaiinc.vpn

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.yabaiinc.vpn.finding.Vault
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts with a key that never leaves the phone's own key store. */
object KeystoreVault : Vault {
    private const val STORE = "AndroidKeyStore"
    private const val NAME = "account"
    private const val NONCE = 12

    private fun key(): SecretKey = KeyStore.getInstance(STORE).apply { load(null) }.getKey(NAME, null) as SecretKey?
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).run {
            init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }

    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    override fun lock(open: ByteArray): ByteArray? = tried { cipher().run { init(Cipher.ENCRYPT_MODE, key()); iv + doFinal(open) } }

    override fun unlock(locked: ByteArray): ByteArray? = tried {
        if (locked.size <= NONCE) null
        else cipher().run { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, locked, 0, NONCE)); doFinal(locked, NONCE, locked.size - NONCE) }
    }

    /** Some phones lose their keys, for example after an update. The user then has to sign in again. */
    private fun tried(what: () -> ByteArray?): ByteArray? = try { what() } catch (_: GeneralSecurityException) { null } catch (_: ProviderException) { null }
}

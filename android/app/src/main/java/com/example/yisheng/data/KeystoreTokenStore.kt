package com.example.yisheng.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.yisheng.core.AuthTokens
import com.example.yisheng.core.TokenStore
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 登录令牌的加密存储。
 *
 * 令牌用 AES-GCM 加密后放在 SharedPreferences 里，密钥由系统密钥库（Android Keystore）生成并保管：
 * 密钥不可导出，只有本机的这个 App 能用它解密。
 */
class KeystoreTokenStore(context: Context) : TokenStore {
    private val prefs = context.getSharedPreferences("auth", Context.MODE_PRIVATE)
    private val lock = Any()

    /** 解密一次后留在内存里，避免每个请求都走一遍密钥库。 */
    private var cached: AuthTokens? = null
    private var loaded = false

    override fun load(): AuthTokens? = synchronized(lock) {
        if (!loaded) {
            cached = runCatching { decrypt() }.getOrNull()
            loaded = true
        }
        cached
    }

    override fun save(tokens: AuthTokens) = synchronized(lock) {
        cached = tokens
        loaded = true
        runCatching {
            val plain = JSONObject()
                .put("accessToken", tokens.accessToken)
                .put("refreshToken", tokens.refreshToken)
                .toString().toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
            val sealed = cipher.iv + cipher.doFinal(plain)
            prefs.edit().putString(KEY, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
        }
        Unit
    }

    override fun clear() = synchronized(lock) {
        cached = null
        loaded = true
        prefs.edit().remove(KEY).apply()
    }

    private fun decrypt(): AuthTokens? {
        val sealed = Base64.decode(prefs.getString(KEY, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
        }
        val json = JSONObject(String(cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES), Charsets.UTF_8))
        return AuthTokens(json.getString("accessToken"), json.getString("refreshToken"))
    }

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }

        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "yisheng-auth-tokens"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY = "tokens"
        const val IV_BYTES = 12
    }
}

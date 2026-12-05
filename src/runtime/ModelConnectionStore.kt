package com.pebblepile.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import com.pebblepile.android.service.ModelRequestException
import com.pebblepile.android.service.NotebookModel
import java.net.URI
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ModelConnection(val endpoint: String, val model: String, val enabled: Boolean, val hasKey: Boolean,
    val titleModel: String = "", val includeHistory: Boolean = false, val includeTentative: Boolean = false)

internal data class ModelCalls(
    val model: String, val includeHistory: Boolean, val includeTentative: Boolean,
    val complete: (NoteContext) -> NoteAnswer, val title: (String) -> String,
)

class ModelConnectionStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("pebblepile_model", Context.MODE_PRIVATE)

    fun read(): ModelConnection = synchronized(lock) {
        ModelConnection(preferences.getString("endpoint", "").orEmpty(), preferences.getString("model", "").orEmpty(),
            preferences.getBoolean("enabled", false), preferences.contains("secret"), preferences.getString("title_model", "").orEmpty(),
            preferences.getBoolean("profile_context_v1", false), preferences.getBoolean("tentative_context_v1", false))
    }

    internal fun debugPaired(): Boolean = debugConnectionAvailable && preferences.contains(DEBUG_PAIR)
    internal fun responseEnabled(): Boolean = if (preferences.contains(DEBUG_PAIR)) debugPaired() else read().enabled

    /** Pairing is a separate grant. Preserve the previous API configuration and its credential. */
    internal fun setDebugPair(token: String?) = synchronized(lock) {
        check(debugConnectionAvailable)
        val edit = preferences.edit().putString("configuration_id", UUID.randomUUID().toString())
        if (token == null) edit.remove(DEBUG_PAIR) else {
            require(Regex("[A-Za-z0-9_-]{16,128}").matches(token)) { "请填写调试桥显示的完整配对口令" }
            val encrypted = try { seal(token) } catch (_: Exception) {
                throw IllegalStateException("设备密钥暂时不可用，请重试")
            }
            edit.putString(DEBUG_PAIR, encrypted)
        }
        check(edit.commit()) { "接入设置暂时无法保存" }
    }

    /** A null key preserves the existing credential only for the same destination. */
    fun save(endpoint: String, model: String, apiKey: String?, enabled: Boolean, titleModel: String = "") = synchronized(lock) {
        val address = endpoint.trim()
        val name = model.trim()
        val uri = if (address.isNotEmpty() || enabled) endpointUri(address) else null
        require(!enabled || name.isNotEmpty()) { "请填写模型名称" }
        require(name.length <= 200 && name.none(Char::isISOControl)) { "请核对模型名称" }
        val titleName = titleModel.trim()
        require(titleName.length <= 200 && titleName.none(Char::isISOControl)) { "请核对命名模型名称" }
        val key = apiKey?.trim()
        require(key == null || key.length <= 8192 && key.none(Char::isISOControl)) { "请核对 API 密钥" }
        val old = read()
        val changedDestination = old.endpoint != address && old.endpoint.isNotBlank() &&
            endpointUri(old.endpoint).authority != uri?.authority
        val edit = preferences.edit().putString("endpoint", address).putString("model", name).putBoolean("enabled", enabled)
            .putBoolean("profile_context_v1", enabled)
            .putBoolean("tentative_context_v1", enabled)
            .putString("title_model", titleName)
            .remove(DEBUG_PAIR)
            .putString("configuration_id", UUID.randomUUID().toString())
        when {
            !key.isNullOrEmpty() -> edit.putString("secret", try { seal(key) } catch (_: Exception) {
                throw IllegalStateException("设备密钥暂时不可用，请重试")
            })
            key != null || changedDestination -> edit.remove("secret")
        }
        check(edit.commit()) { "接入设置暂时无法保存" }
    }

    internal fun session(): NotebookModel? = session(URI::toURL)

    internal fun session(resolveEndpoint: (URI) -> URL): NotebookModel? = synchronized(lock) {
        val version = preferences.getString("configuration_id", null)
        val encryptedPair = preferences.getString(DEBUG_PAIR, null)
        val calls = if (encryptedPair != null) {
            debugModelCalls {
                try { unseal(encryptedPair) } catch (_: Exception) { throw ModelRequestException("配对口令无法读取，请重新配对") }
            }
        } else apiCalls(resolveEndpoint)
        if (calls == null) return@synchronized null
        object : NotebookModel {
            override val model = calls.model
            override val includeHistory = calls.includeHistory
            override val includeTentative = calls.includeTentative
            override fun complete(context: NoteContext) = if (current()) calls.complete(context)
                else throw ModelRequestException("模型接入已更改，请重新请求")
            override fun title(note: String) = if (current()) calls.title(note)
                else throw ModelRequestException("模型接入已更改，请重新请求")

            private fun current() = preferences.getString("configuration_id", null) == version
            override fun ifCurrent(block: () -> Unit): Boolean = synchronized(lock) {
                if (!current()) false else { block(); true }
            }
        }
    }

    private fun apiCalls(resolveEndpoint: (URI) -> URL): ModelCalls? {
        val config = read()
        if (!config.enabled) return null
        val address = resolveEndpoint(endpointUri(config.endpoint))
        val key = preferences.getString("secret", null)?.let {
            try { unseal(it) } catch (_: Exception) { throw ModelRequestException("设备密钥无法读取，请重新填写 API 密钥") }
        }
        return ModelCalls(config.model, config.includeHistory, config.includeHistory && config.includeTentative,
            { NoteHttpClient.complete(address, config.model, key, it) },
            { NoteHttpClient.title(address, config.titleModel.ifBlank { config.model }, key, it) })
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun seal(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun unseal(value: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, 12))
        return String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }

    companion object {
        private val lock = Any()
        private const val ALIAS = "pebblepile_model_api"
        private const val DEBUG_PAIR = "local_debug_pair_v1"

        internal fun endpointUri(value: String): URI {
            val uri = runCatching { URI(value) }.getOrNull()
            require(uri != null && uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
                uri.userInfo == null && uri.query == null && uri.fragment == null) { "请填写 HTTPS 服务地址，密钥请填入专用输入框" }
            val path = uri.path.orEmpty().trimEnd('/')
            return when {
                path.isEmpty() -> uri.resolve("/v1/chat/completions")
                path.endsWith("/v1") -> URI(uri.toString().trimEnd('/') + "/chat/completions")
                else -> uri
            }
        }
    }
}

package com.pebblepile.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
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

class ModelConnectionStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("pebblepile_model", Context.MODE_PRIVATE)

    fun read(): ModelConnection = synchronized(lock) {
        ModelConnection(preferences.getString("endpoint", "").orEmpty(), preferences.getString("model", "").orEmpty(),
            preferences.getBoolean("enabled", false), preferences.contains("secret"), preferences.getString("title_model", "").orEmpty(),
            preferences.getBoolean("profile_context_v1", false), preferences.getBoolean("tentative_context_v1", false))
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
        val config = read()
        if (!config.enabled) return@synchronized null
        val version = preferences.getString("configuration_id", null)
        val address = resolveEndpoint(endpointUri(config.endpoint))
        val key = preferences.getString("secret", null)?.let {
            try { unseal(it) } catch (_: Exception) { throw ModelRequestException("设备密钥无法读取，请重新填写 API 密钥") }
        }
        object : NotebookModel {
            override val model = config.model
            override val includeHistory = config.includeHistory
            override val includeTentative = config.includeHistory && config.includeTentative
            override fun complete(context: NoteContext) = if (current()) NoteHttpClient.complete(address, model, key, context)
                else throw ModelRequestException("模型接入已更改，请重新请求")
            override fun title(note: String) = if (current()) NoteHttpClient.title(address, config.titleModel.ifBlank { model }, key, note)
                else throw ModelRequestException("模型接入已更改，请重新请求")

            private fun current() = preferences.getString("configuration_id", null) == version
            override fun ifCurrent(block: () -> Unit): Boolean = synchronized(lock) {
                if (!current()) false else { block(); true }
            }
        }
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

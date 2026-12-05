package com.pebblepile.android

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import com.pebblepile.android.model.NoteAttachment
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

enum class ModelProvider(val label: String, val defaultModel: String, private val openAiBase: String,
                        private val claudeBase: String, val initialProtocol: ModelProtocol = ModelProtocol.OPENAI) {
    DEEPSEEK("DeepSeek", "deepseek-flash", "https://api.deepseek.com/v1", "https://api.deepseek.com/anthropic"),
    QWEN("千问", "qwen-plus", "https://dashscope.aliyuncs.com/compatible-mode/v1", "https://dashscope.aliyuncs.com/apps/anthropic"),
    ZHIPU("智谱", "glm-4.7", "https://open.bigmodel.cn/api/paas/v4", "https://open.bigmodel.cn/api/anthropic"),
    MINIMAX("MiniMax", "MiniMax-M3.1-Flash", "https://api.minimax.cn/v1", "https://api.minimax.cn/anthropic", ModelProtocol.CLAUDE),
    CUSTOM("自定义供应商", "", "", "");

    fun base(protocol: ModelProtocol) = if (protocol == ModelProtocol.CLAUDE) claudeBase else openAiBase
}

data class ModelConnection(val endpoint: String, val model: String, val enabled: Boolean, val hasKey: Boolean,
    val titleModel: String = "",
    val provider: ModelProvider = ModelProvider.CUSTOM, val protocol: ModelProtocol = ModelProtocol.OPENAI,
    internal val legacyPath: Boolean = false) {
    internal fun sameDestination(provider: ModelProvider, protocol: ModelProtocol, address: String): Boolean {
        if (this.provider != provider || this.protocol != protocol || endpoint.isBlank() || address.isBlank()) return false
        return runCatching {
            ModelConnectionStore.endpointUri(endpoint, protocol, legacyPath) ==
                ModelConnectionStore.endpointUri(address, protocol, legacyPath && endpoint == address.trim())
        }.getOrDefault(false)
    }
}

internal data class ModelCalls(
    val model: String,
    val complete: (NoteContext) -> NoteAnswer, val title: (String) -> String,
    val completeAttachments: ((NoteContext, List<NoteAttachment>) -> NoteAnswer)? = null,
)

class ModelConnectionStore(context: Context) {
    private val files = NoteAttachmentFiles(context.applicationContext)
    private val preferences = context.applicationContext.getSharedPreferences("pebblepile_model", Context.MODE_PRIVATE)

    init {
        // Remove obsolete preferences without changing the active destination or credential.
        synchronized(lock) {
            if (preferences.contains("profile_context_v1") || preferences.contains("tentative_context_v1")) {
                preferences.edit().remove("profile_context_v1").remove("tentative_context_v1").apply()
            }
        }
    }

    fun read(): ModelConnection = synchronized(lock) {
        ModelConnection(preferences.getString("endpoint", "").orEmpty(), preferences.getString("model", "").orEmpty(),
            preferences.getBoolean("enabled", false), preferences.contains("secret"), preferences.getString("title_model", "").orEmpty(),
            ModelProvider.entries.find { it.name == preferences.getString("provider", null) } ?: ModelProvider.CUSTOM,
            ModelProtocol.entries.find { it.name == preferences.getString("protocol", null) } ?: ModelProtocol.OPENAI,
            preferences.getBoolean("legacy_path", !preferences.contains("protocol")))
    }

    internal fun debugPaired(): Boolean = debugConnectionAvailable && preferences.contains(DEBUG_PAIR)
    internal fun responseEnabled(): Boolean = debugPaired() || read().enabled

    internal fun attachmentDestination(): String? = synchronized(lock) {
        if (responseEnabled()) preferences.getString("configuration_id", null) ?: "legacy-connection" else null
    }

    internal fun observeEnabled(onChange: (Boolean) -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "configuration_id") onChange(responseEnabled())
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onChange(responseEnabled())
        return { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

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
    fun connect(endpoint: String, model: String, apiKey: String?, titleModel: String = "",
             provider: ModelProvider = ModelProvider.CUSTOM, protocol: ModelProtocol = ModelProtocol.OPENAI) = synchronized(lock) {
        val address = endpoint.trim()
        val name = model.trim()
        val old = read()
        val legacy = old.legacyPath && old.endpoint == address && provider == ModelProvider.CUSTOM && protocol == old.protocol
        endpointUri(address, protocol, legacy)
        require(provider == ModelProvider.CUSTOM || address == provider.base(protocol)) { "请核对供应商地址" }
        require(name.isNotEmpty()) { "请填写模型名称" }
        require(name.length <= 200 && name.none(Char::isISOControl)) { "请核对模型名称" }
        val titleName = titleModel.trim()
        require(titleName.length <= 200 && titleName.none(Char::isISOControl)) { "请核对命名模型名称" }
        val key = apiKey?.trim()
        require(key == null || key.length <= 8192 && key.none(Char::isISOControl)) { "请核对 API 密钥" }
        val changedDestination = !old.sameDestination(provider, protocol, address)
        require(provider == ModelProvider.CUSTOM || !key.isNullOrEmpty() || key == null && old.hasKey && !changedDestination) {
            "请填写 API 密钥"
        }
        val edit = preferences.edit().putString("endpoint", address).putString("model", name).putBoolean("enabled", true)
            .putString("provider", provider.name).putString("protocol", protocol.name).putBoolean("legacy_path", legacy)
            .putString("title_model", titleName)
            .putString("configuration_id", UUID.randomUUID().toString())
        if (!key.isNullOrEmpty()) {
            edit.putString("secret", try { seal(key) } catch (_: Exception) {
                throw IllegalStateException("设备密钥暂时不可用，请重试")
            })
        } else if (changedDestination || key != null) edit.remove("secret")
        check(edit.commit()) { "接入设置暂时无法保存" }
    }

    fun disconnect() = synchronized(lock) {
        val edit = preferences.edit()
        for (field in listOf("secret", "endpoint", "model", "title_model", "provider", "protocol", "legacy_path")) edit.remove(field)
        check(edit.putBoolean("enabled", false).putString("configuration_id", UUID.randomUUID().toString()).commit()) {
            "接入设置暂时无法保存"
        }
    }

    internal fun session(): NotebookModel? = session(URI::toURL)

    internal fun session(resolveEndpoint: (URI) -> URL): NotebookModel? = synchronized(lock) {
        val version = preferences.getString("configuration_id", null)
        val encryptedPair = if (debugConnectionAvailable) preferences.getString(DEBUG_PAIR, null) else null
        val calls = if (encryptedPair != null) {
            debugModelCalls {
                try { unseal(encryptedPair) } catch (_: Exception) { throw ModelRequestException("配对口令无法读取，请重新配对") }
            }
        } else apiCalls(resolveEndpoint) { preferences.getString("configuration_id", null) == version }
        if (calls == null) return@synchronized null
        object : NotebookModel {
            override val model = calls.model
            override val attachmentDestination = version ?: "legacy-connection"
            override val includeHistory = true
            override val includeTentative = true
            override fun complete(context: NoteContext) = if (current()) calls.complete(context)
                else throw ModelRequestException("模型接入已更改，请重新请求")
            override fun complete(context: NoteContext, attachments: List<NoteAttachment>): NoteAnswer {
                if (attachments.isEmpty()) return complete(context)
                if (!current()) throw ModelRequestException("模型接入已更改，请重新请求")
                return calls.completeAttachments?.invoke(context, attachments)
                    ?: throw ModelRequestException("调试配对仅读取文本，请在 API 接入选择支持附件的模型并解除配对后重试")
            }
            override fun title(note: String) = if (current()) calls.title(note)
                else throw ModelRequestException("模型接入已更改，请重新请求")

            private fun current() = preferences.getString("configuration_id", null) == version
            override fun ifCurrent(block: () -> Unit): Boolean = synchronized(lock) {
                if (!current()) false else { block(); true }
            }
        }
    }

    private fun apiCalls(resolveEndpoint: (URI) -> URL, stillCurrent: () -> Boolean): ModelCalls? {
        val config = read()
        if (!config.enabled) return null
        val address = resolveEndpoint(endpointUri(config.endpoint, config.protocol, config.legacyPath))
        val key = preferences.getString("secret", null)?.let {
            try { unseal(it) } catch (_: Exception) { throw ModelRequestException("设备密钥无法读取，请重新填写 API 密钥") }
        }
        val titleModel = config.titleModel.ifBlank { config.model }
        val attachments = ModelAttachmentTransport(config, address, key, files::openForModel, stillCurrent)
        if (config.protocol == ModelProtocol.CLAUDE) {
            val client = ClaudeMessagesClient(address, key, useBearer = config.provider == ModelProvider.ZHIPU)
            return ModelCalls(config.model,
                { client.complete(config.model, it) }, { client.title(titleModel, it) }, attachments::complete)
        }
        return ModelCalls(config.model,
            { NoteHttpClient.complete(address, config.model, key, it) },
            { NoteHttpClient.title(address, titleModel, key, it) }, attachments::complete)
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

        internal fun endpointUri(value: String, protocol: ModelProtocol = ModelProtocol.OPENAI, legacy: Boolean = false): URI {
            val uri = runCatching { URI(value.trim().trimEnd('/')) }.getOrNull()
            require(uri != null && uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
                uri.userInfo == null && uri.query == null && uri.fragment == null) { "请填写 HTTPS 服务地址，密钥请填入专用输入框" }
            val path = uri.path.orEmpty().trimEnd('/')
            val suffix = when (protocol) {
                ModelProtocol.OPENAI -> "/chat/completions"
                ModelProtocol.CLAUDE -> "/messages"
            }
            if (path.endsWith(suffix) || legacy && path.isNotEmpty() && !path.endsWith("/v1")) return uri
            require(!path.endsWith("/messages") && !path.endsWith("/chat/completions")) { "接口地址与所选协议不符" }
            val version = if (path.isEmpty() || protocol == ModelProtocol.CLAUDE && !path.endsWith("/v1")) "/v1" else ""
            return URI(uri.toString() + version + suffix)
        }
    }
}

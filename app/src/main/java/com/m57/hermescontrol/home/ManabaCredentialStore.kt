package com.m57.hermescontrol.home

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal class ManabaCredentials(
    val host: String,
    val loginId: CharArray,
    val password: CharArray,
) : AutoCloseable {
    override fun close() {
        loginId.fill('\u0000')
        password.fill('\u0000')
    }

    override fun toString(): String = "ManabaCredentials([REDACTED])"
}

internal object ManabaCredentialRecord {
    fun key(
        scope: String,
        host: String,
    ): String = "${scope.length}:$scope${host.lowercase()}"

    fun encode(credentials: ManabaCredentials): String =
        buildJsonObject {
            put("host", credentials.host.lowercase())
            put("loginId", credentials.loginId.concatToString())
            put("password", credentials.password.concatToString())
        }.toString()

    fun decode(value: String?): ManabaCredentials? {
        if (value.isNullOrBlank()) return null
        return runCatching {
            val record = Json.parseToJsonElement(value).jsonObject
            val host = record.getValue("host").jsonPrimitive.content
            val id = record.getValue("loginId").jsonPrimitive.content
            val password = record.getValue("password").jsonPrimitive.content
            if (host.isBlank() || id.isEmpty() || password.isEmpty()) return null
            ManabaCredentials(host, id.toCharArray(), password.toCharArray())
        }.getOrNull()
    }
}

/** Device-local encrypted credentials for WebView autofill fallback, isolated by scope and host. */
internal class ManabaCredentialStore(
    context: Context,
    private val scope: String,
) {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        EncryptedSharedPreferences.create(
            "hermes_manaba_credentials",
            MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
            appContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    suspend fun read(host: String): ManabaCredentials? =
        ManabaCredentialRecord.decode(withContext(Dispatchers.IO) { stored(host) })

    suspend fun savedLoginId(host: String): String? =
        read(host).use { it?.loginId?.concatToString() }

    suspend fun save(
        host: String,
        loginId: String,
        password: String,
    ) = withContext(Dispatchers.IO) {
        if (host.isBlank() || loginId.isEmpty() || password.isEmpty()) return@withContext
        synchronized(writeLock) {
            ManabaCredentials(host.lowercase(), loginId.toCharArray(), password.toCharArray()).use { creds ->
                write(host, ManabaCredentialRecord.encode(creds))
            }
        }
    }

    suspend fun clear(host: String) =
        withContext(Dispatchers.IO) {
            synchronized(writeLock) {
                prefs.edit().remove(ManabaCredentialRecord.key(scope, host)).commit()
            }
        }

    private fun stored(host: String): String? =
        prefs.getString(ManabaCredentialRecord.key(scope, host), null)

    private fun write(
        host: String,
        value: String?,
    ) {
        check(prefs.edit().putString(ManabaCredentialRecord.key(scope, host), value).commit()) {
            "端末に manaba のログイン情報を保存できません。"
        }
    }

    companion object {
        private val writeLock = Any()
    }
}

internal fun manabaJsString(value: String): String =
    JsonPrimitive(value).toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

internal fun manabaFillScript(
    origin: String,
    credentials: ManabaCredentials,
    autoSubmit: Boolean,
): String =
    """
    ((origin, login, password, autoSubmit) => {
      if (!origin.startsWith('https://') || window.location.origin !== origin) return false;

      function visible(element) {
        const rect = element.getBoundingClientRect();
        const win = element.ownerDocument.defaultView;
        if (!rect.width || !rect.height || win.getComputedStyle(element).visibility !== 'visible') return false;
        for (let node = element; node; node = node.parentElement) {
          if (win.getComputedStyle(node).opacity === '0') return false;
        }
        return true;
      }

      function available(input) {
        return !input.matches(':disabled, [readonly]') && visible(input);
      }

      function loginField(input) {
        return ['text', 'email', 'tel'].includes(input.type) &&
          !input.matches('[autocomplete~="one-time-code"], [role="searchbox"]');
      }

      function fill(input, value) {
        if (!input || !input.isConnected) return false;
        const win = input.ownerDocument.defaultView;
        const setter = Object.getOwnPropertyDescriptor(win.HTMLInputElement.prototype, 'value').set;
        setter.call(input, value);
        input.dispatchEvent(new win.Event('input', {bubbles: true, composed: true}));
        input.dispatchEvent(new win.Event('change', {bubbles: true}));
        return true;
      }

      const inputs = Array.from(document.querySelectorAll('input')).filter(available);
      const pass = document.querySelector('#idToken2, input[name="callback_1"]') ||
        inputs.find(input => input.type === 'password' && !input.matches('[autocomplete~="new-password"]'));
      if (!pass || !available(pass)) return false;

      const userById = document.querySelector('#idToken1, input[name="callback_0"], input[autocomplete~="username"]');
      const preceding = inputs.filter(input =>
        loginField(input) && (input.compareDocumentPosition(pass) & Node.DOCUMENT_POSITION_FOLLOWING)).reverse();
      const user = (userById && available(userById)) ? userById :
        (pass.form ? preceding.find(i => i.form === pass.form) : preceding[0]);

      const idFilled = user ? fill(user, login) : false;
      const passFilled = fill(pass, password);
      if (autoSubmit && idFilled && passFilled) {
        const submit = document.querySelector('#loginButton_0') ||
          (pass.form && pass.form.querySelector('input[type="submit"], button[type="submit"]')) ||
          document.querySelector('input[type="submit"], button[type="submit"]');
        if (submit && !submit.disabled) submit.click();
      }
      return passFilled || idFilled;
    })(
      ${manabaJsString(origin)},
      ${manabaJsString(credentials.loginId.concatToString())},
      ${manabaJsString(credentials.password.concatToString())},
      $autoSubmit
    )
    """.trimIndent()

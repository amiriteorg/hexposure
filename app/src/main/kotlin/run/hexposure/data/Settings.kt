package run.hexposure.data

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import run.hexposure.core.Catalogue
import run.hexposure.core.Keys
import run.hexposure.core.Tempo
import run.hexposure.core.Times
import run.hexposure.place.Known
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** What the user chose, and the two keys, which are locked with a key that never leaves the phone's safe hardware. */
class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val safe = Safe()

    var adult: Boolean
        get() = store.getBoolean("adult", false)
        set(value) = store.edit().putBoolean("adult", value).apply()

    var saveToPhotos: Boolean
        get() = store.getBoolean("photos", false)
        set(value) = store.edit().putBoolean("photos", value).apply()

    /** Shows how a wish could go on while somebody types, when the small language model is on the phone. */
    var guess: Boolean
        get() = store.getBoolean("guess", true)
        set(value) = store.edit().putBoolean("guess", value).apply()

    /** How many pictures stand side by side in the gallery. 0 until somebody has chosen. */
    var columns: Int
        get() = store.getInt("columns", 0)
        set(value) = store.edit().putInt("columns", value).apply()

    /** How often a suggestion was taken. Somebody who knows how needs no hint. */
    var taken: Int
        get() = store.getInt("taken", 0)
        set(value) = store.edit().putInt("taken", value).apply()

    /** Whether the question about work in the background was shown. */
    var askedToStay: Boolean
        get() = store.getBoolean("asked_to_stay", false)
        set(value) = store.edit().putBoolean("asked_to_stay", value).apply()

    /** Null lets the app decide by the phone's chip. */
    var npu: Boolean?
        get() = if (store.contains("npu")) store.getBoolean("npu", true) else null
        set(value) = store.edit().apply { if (value == null) remove("npu") else putBoolean("npu", value) }.apply()

    var times: Times
        get() = store.getString("times", null)?.let { runCatching { Catalogue.json.decodeFromString(Times.serializer(), it) }.getOrNull() } ?: Times()
        set(value) = store.edit().putString("times", Catalogue.json.encodeToString(Times.serializer(), value)).apply()

    /** How the parts of a job share its time, for each kind of job. */
    var tempos: Map<String, Tempo>
        get() = store.getString("tempos", null)?.let { runCatching { Catalogue.json.decodeFromString(MapSerializer(String.serializer(), Tempo.serializer()), it) }.getOrNull() } ?: emptyMap()
        set(value) = store.edit().putString("tempos", Catalogue.json.encodeToString(MapSerializer(String.serializer(), Tempo.serializer()), value)).apply()

    /** Videos on the first screen play without sound until somebody asks for it. */
    var sound: Boolean
        get() = store.getBoolean("sound", false)
        set(value) = store.edit().putBoolean("sound", value).apply()

    /** The last form on the Create screen, one for each place. The phone's own has no address. */
    fun draft(place: String): String? = store.getString("draft$place", null)
    fun setDraft(place: String, form: String) = store.edit().putString("draft$place", form).apply()

    /** The place that is chosen, this phone when empty. */
    var place: String
        get() = store.getString("place", "").orEmpty()
        set(value) = store.edit().putString("place", value).apply()

    var computers: List<Known>
        get() = store.getString("computers", null)?.let { runCatching { Catalogue.json.decodeFromString(ListSerializer(Known.serializer()), it) }.getOrNull() } ?: emptyList()
        set(value) = store.edit().putString("computers", Catalogue.json.encodeToString(ListSerializer(Known.serializer()), value)).apply()

    /** A name for this phone that says nothing about it. A computer keeps results for the phone that asked for them. */
    val device: String
        get() = store.getString("device", null) ?: java.util.UUID.randomUUID().toString().take(13).also { store.edit().putString("device", it).apply() }

    fun keys(): Keys = Keys(read("hf"), read("civitai"))
    fun has(name: String): Boolean = store.contains("key_$name")
    fun setKey(name: String, value: String) =
        store.edit().apply { if (value.isBlank()) remove("key_$name") else putString("key_$name", safe.lock(value.trim())) }.apply()

    private fun read(name: String): String? = store.getString("key_$name", null)?.let(safe::open)

    private class Safe {
        private fun key(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(NAME, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
                )
                generateKey()
            }
        }

        fun lock(text: String): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
            return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
        }

        fun open(text: String): String? = try {
            val bytes = Base64.decode(text, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
            cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
        } catch (_: Exception) {
            null
        }

        private companion object { const val NAME = "hexposure" }
    }
}

/** Qualcomm's names of the chips whose AI processor the engine has programs for. */
object Chip {
    private val known = mapOf(
        "SM8850" to Pair("Snapdragon 8 Elite Gen 5", 81), "SM8845" to Pair("Snapdragon 8 Gen 5", 81),
        "SM8750" to Pair("Snapdragon 8 Elite", 79), "SM8650" to Pair("Snapdragon 8 Gen 3", 75),
        "SM8635" to Pair("Snapdragon 8s Gen 3", 73), "SM8550" to Pair("Snapdragon 8 Gen 2", 73),
    )
    private val model: String = Build.SOC_MODEL.orEmpty().uppercase()
    private val found = known.entries.firstOrNull { model.startsWith(it.key) }?.value

    val name: String = found?.first ?: listOf(Build.SOC_MANUFACTURER, Build.SOC_MODEL).filter { !it.isNullOrBlank() && it != Build.UNKNOWN }.joinToString(" ").ifEmpty { Build.HARDWARE }
    val npu: Int? = found?.second
}

package com.inknotes.app.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * What fingerprint / face unlock keeps (biometric.json, never backed up): for each password
 * ([Lock.keyId]) it can open, that lock's key sealed by a key in the phone's secure hardware
 * that only works right after a fingerprint or face check; and the passwords for which the
 * offer to use it was turned down, so it isn't asked again.
 */
class BiometricStore(
    val sealed: MutableMap<String, String> = linkedMapOf(),
    val declined: MutableSet<String> = linkedSetOf(),
    /** Turned off in the settings: not used and not offered. */
    var off: Boolean = false,
) {
    fun has(keyId: String) = keyId in sealed

    /** Drop entries of passwords that no longer exist (changed or removed). */
    fun prune(liveKeyIds: Set<String>): Boolean {
        val before = sealed.size + declined.size
        sealed.keys.retainAll(liveKeyIds)
        declined.retainAll(liveKeyIds)
        return sealed.size + declined.size != before
    }

    fun toJson(): String = JSONObject()
        .put("v", 1)
        .put("keys", JSONObject().apply { sealed.forEach { (k, v) -> put(k, v) } })
        .put("declined", JSONArray(declined.toList()))
        .apply { if (off) put("off", true) }
        .toString()

    companion object {
        fun fromJson(json: String?): BiometricStore {
            val o = runCatching { JSONObject(json ?: return BiometricStore()) }.getOrNull() ?: return BiometricStore()
            val store = BiometricStore()
            o.optJSONObject("keys")?.let { keys ->
                for (k in keys.keys()) keys.optString(k).takeIf { it.isNotEmpty() }?.let { store.sealed[k] = it }
            }
            o.optJSONArray("declined")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotEmpty() }?.let { store.declined += it } }
            store.off = o.optBoolean("off", false)
            return store
        }
    }
}

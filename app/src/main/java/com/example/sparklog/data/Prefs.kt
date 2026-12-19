package com.example.sparklog.data

import android.content.Context

/** Small SharedPreferences wrapper for settings and sync state. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("sparklog", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = sp.getString("serverUrl", "") ?: ""
        set(v) = sp.edit().putString("serverUrl", v.trim().trimEnd('/')).apply()

    /** The sync token, stored encrypted with a Keystore key. A token saved by an older version is encrypted on first read. */
    var token: String
        get() {
            val enc = sp.getString("tokenEnc", null)
            if (enc != null) return SecretBox.decrypt(enc) ?: ""
            val old = sp.getString("token", "").orEmpty()
            if (old.isNotEmpty()) token = old // migrate: encrypt it and remove the plain copy
            return old
        }
        set(v) {
            val t = v.trim()
            val e = sp.edit().remove("token")
            if (t.isEmpty()) e.remove("tokenEnc") else e.putString("tokenEnc", SecretBox.encrypt(t))
            e.apply()
        }

    /** SSH host key of the server, saved the first time the Admin update runs (trust on first use). */
    var sshHostKey: String
        get() = sp.getString("sshHostKey", "") ?: ""
        set(v) = sp.edit().putString("sshHostKey", v).apply()

    /** Highest server timestamp we have pulled so far. */
    var lastPull: Long
        get() = sp.getLong("lastPull", 0L)
        set(v) = sp.edit().putLong("lastPull", v).apply()

    /** Local timestamp of our last successful push. */
    var lastPush: Long
        get() = sp.getLong("lastPush", 0L)
        set(v) = sp.edit().putLong("lastPush", v).apply()

    var reminderHour: Int
        get() = sp.getInt("reminderHour", 16)
        set(v) = sp.edit().putInt("reminderHour", v).apply()

    var reminderMinute: Int
        get() = sp.getInt("reminderMinute", 0)
        set(v) = sp.edit().putInt("reminderMinute", v).apply()

    /** Default markup on material prices, in percent. Jobs can override it. Never shown to customers. */
    var defaultMarkup: Float
        get() = sp.getFloat("defaultMarkup", 30f)
        set(v) = sp.edit().putFloat("defaultMarkup", v).apply()

    /** Default hourly rate for work, kr per hour ex VAT. */
    var hourlyRate: Float
        get() = sp.getFloat("hourlyRate", 0f)
        set(v) = sp.edit().putFloat("hourlyRate", v).apply()

    /** Driving charge, kr per 10 km ex VAT. */
    var ratePer10Km: Float
        get() = sp.getFloat("ratePer10Km", 0f)
        set(v) = sp.edit().putFloat("ratePer10Km", v).apply()

    /** Call-out fee per visit, kr ex VAT (charged per visit when ticked on the work entry). */
    var calloutFee: Float
        get() = sp.getFloat("calloutFee", 0f)
        set(v) = sp.edit().putFloat("calloutFee", v).apply()

    /** Free-text note shown on the home screen (stored on this phone only). */
    var homeNote: String
        get() = sp.getString("homeNote", "") ?: ""
        set(v) = sp.edit().putString("homeNote", v).apply()

    /** Newest supplier invoice (server first-seen marker) the person had on screen; later ones are shown as new. 0 = no baseline yet. */
    var invoicesSeen: Long
        get() = sp.getLong("invoicesSeen", 0L)
        set(v) = sp.edit().putLong("invoicesSeen", v).apply()

    var activeTripId: String?
        get() = sp.getString("activeTripId", null)
        set(v) = sp.edit().putString("activeTripId", v).apply()
}

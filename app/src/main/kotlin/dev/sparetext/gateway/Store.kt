package dev.sparetext.gateway

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString

data class Link(val server: String, val wakeUrl: String?, val config: Config, val deviceName: String)

data class Row(val id: String, val number: String, val inbound: Boolean, val status: String, val error: String?, val at: Long)

/**
 * What the app remembers. The server and its token live in preferences, the texts in a small
 * database. The words of a sent text are never written down. The words of a received one stay only
 * until the server has them.
 */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("gateway", Context.MODE_PRIVATE)
    private val db = Db(context)

    /** Changes when a row does, so the screen can read again. */
    val changes = MutableStateFlow(0)
    val link = MutableStateFlow(readLink())
    val on = MutableStateFlow(prefs.getBoolean("on", true))

    private fun readLink(): Link? {
        val server = prefs.getString("server", null) ?: return null
        val config = runCatching { wire.decodeFromString<Config>(prefs.getString("config", null)!!) }.getOrDefault(Config())
        return Link(server, prefs.getString("wake", null), config, prefs.getString("device", "").orEmpty())
    }

    fun savePairing(server: String, p: PairResponse) {
        prefs.edit()
            .putString("server", server)
            .putString("token", TokenBox.seal(p.token))
            .putString("wake", p.wake?.url?.ifBlank { null })
            .putString("config", wire.encodeToString(p.config))
            .putString("device", p.device.name)
            .putBoolean("on", true)
            .apply()
        on.value = true
        link.value = readLink()
    }

    fun saveAnswer(r: SyncResponse) {
        prefs.edit().putString("config", wire.encodeToString(r.config)).apply {
            r.wake?.url?.ifBlank { null }?.let { putString("wake", it) }
            if (r.device.name.isNotBlank()) putString("device", r.device.name)
        }.apply()
        link.value = readLink()
    }

    fun token(): String? = prefs.getString("token", null)?.let(TokenBox::open)

    fun setOn(value: Boolean) {
        prefs.edit().putBoolean("on", value).apply()
        on.value = value
    }

    @Synchronized
    fun forget() {
        prefs.edit().clear().apply()
        db.writableDatabase.run {
            delete("sent", null, null)
            delete("received", null, null)
        }
        link.value = null
        changed()
    }

    /**
     * Starts a text, or says false when this id was already handled. A text can arrive twice (an
     * answer got lost on the way), and it must never go out twice, so its result is reported again.
     * Only a text that failed starts over, when somebody pressed Retry and it comes back as attempt 1.
     */
    @Synchronized
    fun begin(job: Job, parts: Int): Boolean {
        val values = ContentValues().apply {
            put("id", job.id)
            put("number", job.to)
            put("parts", parts)
            put("at", System.currentTimeMillis())
        }
        if (job.attempt <= 1) db.writableDatabase.delete("sent", "id = ? AND status = 'failed'", arrayOf(job.id))
        val fresh = db.writableDatabase.insertWithOnConflict("sent", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
        if (!fresh) db.writableDatabase.execSQL("UPDATE sent SET dirty = 1 WHERE id = ? AND status != 'sending'", arrayOf(job.id))
        changed()
        return fresh
    }

    /** The radio or the carrier answered for one part. */
    @Synchronized
    fun answer(id: String, answer: Answer) {
        val now = db.readableDatabase.rawQuery("SELECT parts, sent, delivered, status, error FROM sent WHERE id = ?", arrayOf(id)).use {
            if (!it.moveToFirst()) return
            Progress(it.getInt(0), it.getInt(1), it.getInt(2), it.getString(3), it.getString(4))
        }
        val next = now.after(answer)
        if (next == now) return
        val values = ContentValues().apply {
            put("sent", next.sent)
            put("delivered", next.delivered)
            put("status", next.status)
            put("error", next.error)
            if (next.status != now.status) {
                put("dirty", 1)
                put("at", System.currentTimeMillis())
            }
        }
        db.writableDatabase.update("sent", values, "id = ?", arrayOf(id))
        changed()
    }

    @Synchronized
    fun addReceived(from: String, text: String, at: Long) {
        val values = ContentValues().apply {
            put("number", from)
            put("text", text)
            put("at", at)
        }
        db.writableDatabase.insert("received", null, values)
        changed()
    }

    @Synchronized
    fun results(limit: Int = 100): List<Result> =
        db.readableDatabase.rawQuery("SELECT id, status, at, error FROM sent WHERE dirty = 1 ORDER BY at LIMIT $limit", null).use {
            buildList { while (it.moveToNext()) add(Result(it.getString(0), it.getString(1), iso(it.getLong(2)), it.getString(3))) }
        }

    @Synchronized
    fun received(limit: Int = 50): List<Received> =
        db.readableDatabase.rawQuery("SELECT rowid, number, text, at FROM received WHERE text IS NOT NULL ORDER BY rowid LIMIT $limit", null).use {
            buildList {
                while (it.moveToNext()) add(Received("open-${it.getLong(3)}-${it.getLong(0)}", it.getString(1), it.getString(2), iso(it.getLong(3))))
            }
        }

    /** The server has these. A result that changed while the request was on its way stays for the next one. */
    @Synchronized
    fun acknowledge(results: List<Result>, received: List<Received>) {
        val w = db.writableDatabase
        for (r in results) w.execSQL("UPDATE sent SET dirty = 0 WHERE id = ? AND status = ?", arrayOf(r.id, r.status))
        for (r in received) w.execSQL("UPDATE received SET text = NULL WHERE rowid = ?", arrayOf(r.localId.substringAfterLast('-')))
        // Ids are kept for a week, far longer than a server hands the same text out again.
        val old = arrayOf((System.currentTimeMillis() - 7 * 86_400_000L).toString())
        w.delete("sent", "at < ? AND dirty = 0", old)
        w.delete("received", "at < ? AND text IS NULL", old)
        changed()
    }

    @Synchronized
    fun recent(limit: Int = 50): List<Row> = db.readableDatabase.rawQuery(
        "SELECT id, number, 0, status, error, at FROM sent UNION ALL " +
            "SELECT 'r' || rowid, number, 1, CASE WHEN text IS NULL THEN 'received' ELSE 'waiting' END, NULL, at FROM received " +
            "ORDER BY 6 DESC LIMIT $limit",
        null,
    ).use {
        buildList {
            while (it.moveToNext()) add(Row(it.getString(0), it.getString(1), it.getInt(2) == 1, it.getString(3), it.getString(4), it.getLong(5)))
        }
    }

    private fun changed() {
        changes.value++
    }

    private fun iso(ms: Long): String = Instant.ofEpochMilli(ms).toString()

    private class Db(context: Context) : SQLiteOpenHelper(context, "texts.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE sent (id TEXT PRIMARY KEY, number TEXT NOT NULL, parts INTEGER NOT NULL, sent INTEGER NOT NULL DEFAULT 0, " +
                    "delivered INTEGER NOT NULL DEFAULT 0, status TEXT NOT NULL DEFAULT 'sending', error TEXT, at INTEGER NOT NULL, dirty INTEGER NOT NULL DEFAULT 0)",
            )
            db.execSQL("CREATE TABLE received (rowid INTEGER PRIMARY KEY AUTOINCREMENT, number TEXT NOT NULL, text TEXT, at INTEGER NOT NULL)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}

/** Seals the server's token with a key that never leaves this phone's keystore. */
private object TokenBox {
    private const val ALIAS = "gateway-token"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    fun seal(token: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(token.toByteArray()), Base64.NO_WRAP)
    }

    fun open(sealed: String): String? = runCatching {
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
        String(cipher.doFinal(bytes, 12, bytes.size - 12))
    }.getOrNull()
}

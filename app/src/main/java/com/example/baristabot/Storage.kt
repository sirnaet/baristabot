package com.example.baristabot

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import org.json.JSONArray
import org.json.JSONObject

/** One drink the user picked / had. Rating is null until they rate it. */
class HistoryEntry(val drinkName: String, val rating: Int?, val createdAt: String, val id: Long = 0)

/** One saved chat message, so the conversation survives closing the app. */
class StoredMessage(val fromUser: Boolean, val text: String, val suggestions: List<Suggestion>)

/** Local accounts, picks and chat history, stored in a SQLite file on the phone. */
class AppDb(context: Context) : SQLiteOpenHelper(context, "coffee.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE users(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            email TEXT UNIQUE NOT NULL,
            pw_hash TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE history(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL,
            drink_name TEXT NOT NULL,
            rating INTEGER,
            created_at TEXT DEFAULT CURRENT_TIMESTAMP)""")
        createMessages(db)
    }

    // Version 1 -> 2 added the messages table. Existing accounts and picks are kept.
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createMessages(db)
    }

    private fun createMessages(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS messages(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL,
            from_user INTEGER NOT NULL,
            text TEXT NOT NULL,
            suggestions TEXT,
            created_at TEXT DEFAULT CURRENT_TIMESTAMP)""")
    }

    // ---------------- users ----------------
    /** Returns the new user id, or null if the email is taken. */
    fun createUser(email: String, pwHash: String): Long? = try {
        writableDatabase.insertOrThrow("users", null, ContentValues().apply {
            put("email", email); put("pw_hash", pwHash)
        })
    } catch (e: SQLiteConstraintException) {
        null
    }

    /** (id, password hash) or null. */
    fun findUser(email: String): Pair<Long, String>? =
        readableDatabase.rawQuery("SELECT id, pw_hash FROM users WHERE email=?", arrayOf(email)).use { c ->
            if (c.moveToFirst()) c.getLong(0) to c.getString(1) else null
        }

    // ---------------- picks / history ----------------
    /** If the last entry is the same drink with no rating, a new rating updates it
     *  ("I'll have a Latte" then "I loved the Latte" is one entry). */
    fun addHistory(userId: Long, drink: String, rating: Int?) {
        val db = writableDatabase
        if (rating != null) {
            val lastId = db.rawQuery(
                "SELECT id, drink_name, rating FROM history WHERE user_id=? ORDER BY id DESC LIMIT 1",
                arrayOf(userId.toString())
            ).use { c ->
                if (c.moveToFirst() && c.getString(1) == drink && c.isNull(2)) c.getLong(0) else null
            }
            if (lastId != null) {
                db.execSQL("UPDATE history SET rating=? WHERE id=?", arrayOf<Any>(rating, lastId))
                return
            }
        }
        db.execSQL("INSERT INTO history(user_id, drink_name, rating) VALUES(?,?,?)",
            arrayOf<Any?>(userId, drink, rating))
    }

    /** Newest first. */
    fun getHistory(userId: Long, limit: Int): List<HistoryEntry> =
        readableDatabase.rawQuery(
            "SELECT id, drink_name, rating, created_at FROM history WHERE user_id=? ORDER BY id DESC LIMIT ?",
            arrayOf(userId.toString(), limit.toString())
        ).use { c ->
            val out = mutableListOf<HistoryEntry>()
            while (c.moveToNext()) {
                out += HistoryEntry(
                    c.getString(1), if (c.isNull(2)) null else c.getInt(2), c.getString(3) ?: "", c.getLong(0)
                )
            }
            out
        }

    /** Used by the "My picks" screen when the user taps a star. */
    fun rateEntry(userId: Long, entryId: Long, rating: Int) {
        writableDatabase.execSQL("UPDATE history SET rating=? WHERE id=? AND user_id=?",
            arrayOf<Any>(rating, entryId, userId))
    }

    // ---------------- saved conversation ----------------
    fun saveMessage(userId: Long, m: StoredMessage) {
        writableDatabase.execSQL(
            "INSERT INTO messages(user_id, from_user, text, suggestions) VALUES(?,?,?,?)",
            arrayOf<Any?>(userId, if (m.fromUser) 1 else 0, m.text,
                if (m.suggestions.isEmpty()) null else suggestionsToJson(m.suggestions))
        )
    }

    /** The latest [limit] messages, oldest first. */
    fun loadMessages(userId: Long, limit: Int): List<StoredMessage> =
        readableDatabase.rawQuery(
            "SELECT from_user, text, suggestions FROM " +
                    "(SELECT id, from_user, text, suggestions FROM messages WHERE user_id=? ORDER BY id DESC LIMIT ?) " +
                    "ORDER BY id ASC",
            arrayOf(userId.toString(), limit.toString())
        ).use { c ->
            val out = mutableListOf<StoredMessage>()
            while (c.moveToNext()) {
                out += StoredMessage(c.getInt(0) == 1, c.getString(1), suggestionsFromJson(c.getString(2)))
            }
            out
        }

    fun clearMessages(userId: Long) {
        writableDatabase.execSQL("DELETE FROM messages WHERE user_id=?", arrayOf<Any>(userId))
    }

    private fun suggestionsToJson(list: List<Suggestion>): String {
        val arr = JSONArray()
        for (s in list) {
            arr.put(JSONObject()
                .put("name", s.name).put("match", s.match).put("notes", s.flavorNotes)
                .put("cat", s.category).put("temp", s.temperature)
                .put("s", s.strength.toDouble()).put("m", s.milk.toDouble())
                .put("sw", s.sweetness.toDouble()).put("c", s.caffeine.toDouble())
                .put("tag", s.tag))
        }
        return arr.toString()
    }

    private fun suggestionsFromJson(json: String?): List<Suggestion> {
        if (json.isNullOrEmpty()) return emptyList()
        return try {
            val arr = JSONArray(json)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Suggestion(
                    o.getString("name"), o.getDouble("match"), o.optString("notes", ""),
                    o.optString("cat", ""), o.optString("temp", ""),
                    o.optDouble("s", 0.0).toFloat(), o.optDouble("m", 0.0).toFloat(),
                    o.optDouble("sw", 0.0).toFloat(), o.optDouble("c", 0.0).toFloat(),
                    o.optString("tag", "")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}

/** The chat engine's view of one user's history. */
interface Store {
    fun history(limit: Int = 50): List<HistoryEntry>
    fun log(drink: String, rating: Int?)
}

class DbStore(private val userId: Long) : Store {
    override fun history(limit: Int) = Graph.db.getHistory(userId, limit)
    override fun log(drink: String, rating: Int?) = Graph.db.addHistory(userId, drink, rating)
}

/** Salted PBKDF2 password hashing (never store plain passwords, even locally). */
object Passwords {
    private const val ITERATIONS = 120_000

    fun hash(password: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(salt, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(derive(password, salt), Base64.NO_WRAP)
    }

    fun verify(password: String, stored: String): Boolean {
        val parts = stored.split(":")
        if (parts.size != 2) return false
        val salt = Base64.decode(parts[0], Base64.NO_WRAP)
        return MessageDigest.isEqual(derive(password, salt), Base64.decode(parts[1], Base64.NO_WRAP))
    }

    private fun derive(password: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)).encoded
}
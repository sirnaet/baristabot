package com.example.baristabot

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** A recommended drink as shown on a card. strength/milk/sweetness/caffeine are 0-1 for the meters. */
class Suggestion(
    val name: String,
    val match: Double,
    val flavorNotes: String = "",
    val category: String = "",
    val temperature: String = "",
    val strength: Float = 0f,
    val milk: Float = 0f,
    val sweetness: Float = 0f,
    val caffeine: Float = 0f,
    val tag: String = ""
)

enum class Session { Loading, LoggedOut, LoggedIn }

private val Context.dataStore by preferencesDataStore(name = "session")
private val USER_KEY = longPreferencesKey("user_id")

/** Remembers who is logged in, so the app opens straight into the chat next time. */
class SessionStore(private val context: Context) {
    private val userId: Flow<Long?> = context.dataStore.data.map { it[USER_KEY] }
    val session: Flow<Session> = userId.map { if (it == null) Session.LoggedOut else Session.LoggedIn }
    suspend fun currentUserId(): Long? = userId.first()
    suspend fun save(id: Long) { context.dataStore.edit { it[USER_KEY] = id } }
    suspend fun clear() { context.dataStore.edit { it.remove(USER_KEY) } }
}

/** Tiny service locator (swap for Hilt/Koin later if you like). */
object Graph {
    lateinit var sessionStore: SessionStore
    lateinit var db: AppDb
    lateinit var recommender: Recommender
    lateinit var engine: ChatEngine

    fun init(context: Context) {
        if (::sessionStore.isInitialized) return
        val app = context.applicationContext
        sessionStore = SessionStore(app)
        db = AppDb(app)
        val json = app.assets.open("model.json").bufferedReader().use { it.readText() }
        recommender = Recommender(json)
        engine = ChatEngine(recommender)
    }
}
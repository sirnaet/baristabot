package com.example.baristabot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------------- Auth (local accounts, stored on the phone) ----------------
data class AuthUiState(val loading: Boolean = false, val error: String? = null)

private sealed class AuthResult {
    class Ok(val userId: Long) : AuthResult()
    class Error(val message: String) : AuthResult()
}

class AuthViewModel : ViewModel() {
    private val _state = MutableStateFlow(AuthUiState())
    val state: StateFlow<AuthUiState> = _state.asStateFlow()

    fun submit(email: String, password: String, register: Boolean) {
        val e = email.trim().lowercase()
        if (!e.contains("@") || password.length < 8) {
            _state.value = AuthUiState(error = "Enter a valid email and a password of 8+ characters")
            return
        }
        viewModelScope.launch {
            _state.value = AuthUiState(loading = true)
            val result = withContext(Dispatchers.IO) {
                if (register) {
                    val id = Graph.db.createUser(e, Passwords.hash(password))
                    if (id == null) AuthResult.Error("An account with this email already exists")
                    else AuthResult.Ok(id)
                } else {
                    val user = Graph.db.findUser(e)
                    if (user == null || !Passwords.verify(password, user.second))
                        AuthResult.Error("Wrong email or password")
                    else AuthResult.Ok(user.first)
                }
            }
            when (result) {
                is AuthResult.Ok -> {
                    Graph.sessionStore.save(result.userId) // session flips -> UI moves to the app
                    _state.value = AuthUiState()
                }
                is AuthResult.Error -> _state.value = AuthUiState(error = result.message)
            }
        }
    }
}

// ---------------- Chat (with memory) ----------------
data class UiMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val suggestions: List<Suggestion> = emptyList(),
    val quickReplies: List<String> = emptyList(),
    val isError: Boolean = false
)

class ChatViewModel : ViewModel() {
    private var nextId = 1L
    private var loadedFor: Long? = null
    private val ctx = ChatContext() // short-term memory: what we're talking about right now

    private val _messages = MutableStateFlow<List<UiMessage>>(emptyList())
    val messages: StateFlow<List<UiMessage>> = _messages.asStateFlow()
    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()

    /** Long-term memory: restore the saved conversation and greet the user using their last pick. */
    fun load() {
        viewModelScope.launch {
            val uid = Graph.sessionStore.currentUserId() ?: return@launch
            if (loadedFor == uid) return@launch
            loadedFor = uid
            val (saved, last) = withContext(Dispatchers.IO) {
                Graph.db.loadMessages(uid, 60) to Graph.db.getHistory(uid, 1).firstOrNull()
            }
            val restored = saved.map { UiMessage(nextId++, it.fromUser, it.text, it.suggestions) }
            _messages.value = restored + welcome(last)
        }
    }

    /** Greeting that shows the bot remembers the user. Not saved, so it never piles up. */
    private fun welcome(last: HistoryEntry?): UiMessage {
        if (last == null) {
            return UiMessage(
                nextId++, false,
                "Hi! ☕ I'm Barista Bot. Tell me what you're in the mood for, or ask for a recommendation. " +
                        "Tap “I'll have this” on a drink and I'll remember it for next time.",
                quickReplies = STARTER_CHIPS
            )
        }
        val name = last.drinkName
        val text: String
        val chips: List<String>
        if (last.rating == null) {
            text = "Welcome back! ☕ Last time you picked $name. How was it?"
            chips = listOf("I loved the $name", "I liked the $name", "I didn't like the $name", "Something new")
        } else {
            text = "Welcome back! ☕ Last time you picked $name and rated it ${last.rating}/5. What are you in the mood for today?"
            chips = listOf("Something like $name", "Something new", "My favourites", "Show the menu")
        }
        return UiMessage(nextId++, false, text, quickReplies = chips)
    }

    fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || _sending.value) return
        _messages.update { it + UiMessage(nextId++, true, clean) }
        _sending.value = true

        viewModelScope.launch {
            try {
                val uid = Graph.sessionStore.currentUserId()
                if (uid == null) {
                    Graph.sessionStore.clear() // no logged-in user -> back to login
                    return@launch
                }
                // The model runs on the phone; keep it off the main thread anyway (it uses the database).
                val reply = withContext(Dispatchers.IO) {
                    Graph.db.saveMessage(uid, StoredMessage(true, clean, emptyList()))
                    Graph.engine.respond(clean, DbStore(uid), ctx)
                }
                delay(400) // a short pause so the answer feels like a conversation
                val id = nextId++
                _messages.update { it + UiMessage(id, false, "") }
                // Reveal the text a few characters at a time, like it's being typed.
                val full = reply.text
                var shown = 0
                while (shown < full.length) {
                    shown = minOf(full.length, shown + 4)
                    val part = full.substring(0, shown)
                    _messages.update { list -> list.map { if (it.id == id) it.copy(text = part) else it } }
                    delay(12)
                }
                _messages.update { list ->
                    list.map {
                        if (it.id == id) it.copy(suggestions = reply.suggestions, quickReplies = reply.quickReplies)
                        else it
                    }
                }
                withContext(Dispatchers.IO) {
                    Graph.db.saveMessage(uid, StoredMessage(false, full, reply.suggestions))
                }
            } catch (e: Exception) {
                _messages.update {
                    it + UiMessage(nextId++, false, "Something went wrong. Please try again.", isError = true)
                }
            } finally {
                _sending.value = false
            }
        }
    }

    /** Clears the conversation. Picks and ratings are kept, so the bot still knows the user's taste. */
    fun clearChat() {
        if (_sending.value) return
        viewModelScope.launch {
            val uid = Graph.sessionStore.currentUserId() ?: return@launch
            val last = withContext(Dispatchers.IO) {
                Graph.db.clearMessages(uid)
                Graph.db.getHistory(uid, 1).firstOrNull()
            }
            ctx.clear()
            _messages.value = listOf(welcome(last))
        }
    }

    /** Called on logout so the next user doesn't see this conversation. */
    fun reset() {
        loadedFor = null
        ctx.clear()
        _messages.value = emptyList()
        _sending.value = false
    }
}

// ---------------- My picks ----------------
class PicksViewModel : ViewModel() {
    private val _entries = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val entries: StateFlow<List<HistoryEntry>> = _entries.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            val uid = Graph.sessionStore.currentUserId() ?: return@launch
            _entries.value = withContext(Dispatchers.IO) { Graph.db.getHistory(uid, 200) }
        }
    }

    /** Rating a drink here changes future recommendations too. */
    fun rate(entryId: Long, rating: Int) {
        viewModelScope.launch {
            val uid = Graph.sessionStore.currentUserId() ?: return@launch
            withContext(Dispatchers.IO) { Graph.db.rateEntry(uid, entryId, rating) }
            refresh()
        }
    }

    fun clear() { _entries.value = emptyList() }
}
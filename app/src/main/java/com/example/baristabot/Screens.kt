@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.baristabot

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

// =====================================================================
// Login
// =====================================================================
@Composable
fun LoginScreen(vm: AuthViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var register by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme

    Column(
        Modifier.fillMaxSize().padding(24.dp).imePadding(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Avatar(88.dp)
        Spacer(Modifier.height(16.dp))
        Text("Barista Bot", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            if (register) "Create an account so I can remember your favourites."
            else "Log in and I'll pick up where we left off.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))
        Card(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    email, { email = it }, label = { Text("Email") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    password, { password = it }, label = { Text("Password (8+ characters)") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                state.error?.let { Text(it, color = colors.error) }
                Button(
                    onClick = { vm.submit(email, password, register) },
                    enabled = !state.loading && email.isNotBlank() && password.length >= 8,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (state.loading) "Please wait…" else if (register) "Create account" else "Log in") }
            }
        }
        TextButton(onClick = { register = !register }) {
            Text(if (register) "I already have an account" else "New here? Create an account")
        }
    }
}

// =====================================================================
// Main layout: Chat | My picks
// =====================================================================
@Composable
fun MainScaffold(chatVm: ChatViewModel, picksVm: PicksViewModel, onLogout: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(0) }
    // Hide the bottom bar while the keyboard is open so it doesn't float above the keyboard.
    val keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Scaffold(bottomBar = {
        if (!keyboardOpen) {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0, onClick = { tab = 0 },
                    icon = { Text("💬") }, label = { Text("Chat") }
                )
                NavigationBarItem(
                    selected = tab == 1, onClick = { tab = 1 },
                    icon = { Text("☕") }, label = { Text("My picks") }
                )
            }
        }
    }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (tab == 0) ChatScreen(chatVm, onClear = { chatVm.clearChat() })
            else PicksScreen(picksVm, onLogout)
        }
    }
}

// =====================================================================
// Chat
// =====================================================================
@Composable
fun ChatScreen(vm: ChatViewModel, onClear: () -> Unit) {
    val messages by vm.messages.collectAsStateWithLifecycle()
    val sending by vm.sending.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var input by rememberSaveable { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme

    // "Typing…" dots show until the reply starts to appear.
    val typing = sending && messages.lastOrNull()?.fromUser == true

    LaunchedEffect(messages.size, messages.lastOrNull()?.text?.length, typing) {
        val count = messages.size + if (typing) 1 else 0
        if (count > 0) listState.scrollToItem(count - 1)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        ChatTopBar(onClear)
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items(messages, key = { it.id }) { msg ->
                MessageItem(
                    msg = msg,
                    showQuickReplies = msg.id == messages.lastOrNull()?.id && !sending,
                    onSend = { vm.send(it) }
                )
            }
            if (typing) item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Avatar(32.dp)
                    Surface(shape = assistantShape, color = colors.surfaceVariant) {
                        TypingDots(Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                    }
                }
            }
        }
        InputBar(
            value = input, onChange = { input = it }, enabled = !sending,
            onSend = { vm.send(input); input = "" }
        )
    }
}

private val assistantShape = RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp)
private val userShape = RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)

@Composable
private fun Avatar(size: Dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center
    ) { Text("☕", fontSize = (size.value * 0.5f).sp) }
}

@Composable
private fun ChatTopBar(onClear: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Avatar(40.dp)
            Column(Modifier.weight(1f)) {
                Text("Barista Bot", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "Remembers what you pick",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onClear) { Text("Clear chat") }
        }
    }
}

@Composable
private fun InputBar(value: String, onChange: (String) -> Unit, enabled: Boolean, onSend: () -> Unit) {
    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value, onChange, modifier = Modifier.weight(1f),
                placeholder = { Text("Message Barista Bot…") },
                shape = RoundedCornerShape(24.dp), maxLines = 4
            )
            FilledIconButton(onClick = onSend, enabled = enabled && value.isNotBlank()) {
                Text("↑", style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}

@Composable
private fun TypingDots(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "typing")
    val phase by transition.animateFloat(
        initialValue = 0f, targetValue = 3f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "phase"
    )
    Text(
        "●".repeat(phase.toInt().coerceAtMost(2) + 1),
        color = MaterialTheme.colorScheme.outline,
        modifier = modifier
    )
}

@Composable
private fun MessageItem(msg: UiMessage, showQuickReplies: Boolean, onSend: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme

    if (msg.fromUser) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Surface(shape = userShape, color = colors.primary, modifier = Modifier.widthIn(max = 300.dp)) {
                Text(
                    msg.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    color = colors.onPrimary
                )
            }
        }
        return
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Avatar(32.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (msg.text.isNotEmpty()) {
                Surface(
                    shape = assistantShape,
                    color = if (msg.isError) colors.errorContainer else colors.surfaceVariant,
                    modifier = Modifier.widthIn(max = 320.dp)
                ) {
                    SelectionContainer {
                        Text(
                            msg.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            color = if (msg.isError) colors.onErrorContainer else colors.onSurface
                        )
                    }
                }
            }
            if (msg.suggestions.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(msg.suggestions) { s ->
                        DrinkCard(
                            s,
                            onDetails = { onSend("Tell me more about ${s.name}") },
                            onPick = { onSend("I'll have the ${s.name}") }
                        )
                    }
                }
            }
            if (showQuickReplies && msg.quickReplies.isNotEmpty()) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    msg.quickReplies.forEach { q ->
                        AssistChip(onClick = { onSend(q) }, label = { Text(q) })
                    }
                }
            }
        }
    }
}

// =====================================================================
// Drink card
// =====================================================================
@Composable
private fun DrinkCard(s: Suggestion, onDetails: () -> Unit, onPick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(
        Modifier.width(260.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.tag.isNotEmpty()) {
                Text(
                    s.tag.uppercase(), style = MaterialTheme.typography.labelSmall,
                    color = colors.secondary, fontWeight = FontWeight.Bold
                )
            }
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(
                        s.name, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${s.category.replaceFirstChar { it.uppercase() }} · ${s.temperature}",
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant
                    )
                }
                Surface(shape = RoundedCornerShape(50), color = colors.primaryContainer) {
                    Text(
                        "${(s.match * 100).toInt()}%",
                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onPrimaryContainer, fontWeight = FontWeight.Bold
                    )
                }
            }
            if (s.flavorNotes.isNotEmpty()) {
                Text(
                    s.flavorNotes, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            Meter("Strength", s.strength)
            Meter("Milk", s.milk)
            Meter("Sweetness", s.sweetness)
            Meter("Caffeine", s.caffeine)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onDetails, modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) { Text("Details") }
                Button(
                    onClick = onPick, modifier = Modifier.weight(1.4f),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) { Text("I'll have this") }
            }
        }
    }
}

@Composable
private fun Meter(label: String, value: Float) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label, style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant, modifier = Modifier.width(68.dp)
        )
        Box(
            Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(colors.surfaceVariant)
        ) {
            Box(Modifier.fillMaxWidth(value.coerceIn(0f, 1f)).fillMaxHeight().background(colors.primary))
        }
    }
}

// =====================================================================
// My picks
// =====================================================================
@Composable
fun PicksScreen(vm: PicksViewModel, onLogout: () -> Unit) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() } // reload every time the tab opens

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("My picks", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "Everything you've picked. Tap the stars to rate a drink, and I'll use it for future recommendations.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item { SummaryCard(entries) }
        if (entries.isEmpty()) {
            item {
                Text(
                    "No picks yet. Ask the bot for a recommendation and tap “I'll have this”.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        items(entries, key = { it.id }) { e -> PickRow(e) { rating -> vm.rate(e.id, rating) } }
        item {
            OutlinedButton(onClick = onLogout, modifier = Modifier.fillMaxWidth()) { Text("Log out") }
        }
    }
}

@Composable
private fun SummaryCard(entries: List<HistoryEntry>) {
    val rated = entries.mapNotNull { it.rating }
    val avg = if (rated.isEmpty()) "–" else "%.1f".format(rated.average())
    val favourite = entries.groupBy { it.drinkName }.maxByOrNull { it.value.size }?.key ?: "–"
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp)) {
            Stat("Picks", entries.size.toString())
            Stat("Avg rating", avg)
            Stat("Favourite", favourite)
        }
    }
}

@Composable
private fun RowScope.Stat(label: String, value: String) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onPrimaryContainer
        )
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
private fun PickRow(e: HistoryEntry, onRate: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceVariant)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(e.drinkName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (e.rating == null) "Not rated yet · ${e.createdAt.take(10)}" else e.createdAt.take(10),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                )
            }
            Stars(e.rating, onRate)
        }
    }
}

@Composable
private fun Stars(rating: Int?, onRate: (Int) -> Unit) {
    Row {
        for (i in 1..5) {
            Text(
                if (rating != null && i <= rating) "★" else "☆",
                fontSize = 26.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { onRate(i) }.padding(horizontal = 1.dp)
            )
        }
    }
}
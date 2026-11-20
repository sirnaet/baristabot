package com.example.baristabot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Graph.init(applicationContext)
        setContent {
            BaristaTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { Root() }
            }
        }
    }
}

@Composable
private fun Root() {
    val session by Graph.sessionStore.session.collectAsStateWithLifecycle(initialValue = Session.Loading)
    val chatVm: ChatViewModel = viewModel()
    val picksVm: PicksViewModel = viewModel()
    val scope = rememberCoroutineScope()

    // Load the user's saved conversation after login; wipe the screen state after logout.
    LaunchedEffect(session) {
        when (session) {
            Session.LoggedIn -> chatVm.load()
            Session.LoggedOut -> { chatVm.reset(); picksVm.clear() }
            Session.Loading -> {}
        }
    }

    when (session) {
        Session.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        Session.LoggedOut -> LoginScreen()
        Session.LoggedIn -> MainScaffold(
            chatVm, picksVm,
            onLogout = { scope.launch { Graph.sessionStore.clear() } }
        )
    }
}
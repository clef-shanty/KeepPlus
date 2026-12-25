package com.keepplus.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.keepplus.app.ui.EditorScreen
import com.keepplus.app.ui.EditorViewModel
import com.keepplus.app.ui.HomeScreen
import com.keepplus.app.ui.HomeViewModel
import com.keepplus.app.ui.KeepPlusTheme
import com.keepplus.app.ui.SyncScreen
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    /** A note to open because its reminder was tapped. */
    private val requested = MutableStateFlow<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // After a restart the intent is the old one, already dealt with.
        if (savedInstanceState == null) request(intent)
        val app = application as KeepPlusApp
        setContent { KeepPlusTheme { KeepPlusNavigation(app, requested) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        request(intent)
    }

    private fun request(intent: Intent) {
        intent.getLongExtra(EXTRA_NOTE, 0).takeIf { it != 0L }?.let { requested.value = it }
    }

    override fun onStart() {
        super.onStart()
        (application as KeepPlusApp).sync.start()
    }

    override fun onStop() {
        super.onStop()
        (application as KeepPlusApp).sync.stop()
    }

    companion object {
        const val EXTRA_NOTE = "note"
    }
}

@Composable
fun KeepPlusNavigation(app: KeepPlusApp, requested: MutableStateFlow<Long?>) {
    val repository = app.repository
    val nav = rememberNavController()
    fun open(id: Long, isNew: Boolean) = nav.navigate("note/$id?new=$isNew")
    // Only the screen on top may close itself, so a double tap cannot pop two.
    fun close(entry: NavBackStackEntry) { if (nav.currentBackStackEntry == entry) nav.popBackStack() }

    NavHost(nav, startDestination = "home") {
        composable("home") {
            HomeScreen(viewModel { HomeViewModel(repository) }, onOpen = ::open, onOpenSync = { nav.navigate("sync") })
        }
        composable("sync") { entry -> SyncScreen(app, onClose = { close(entry) }) }
        composable(
            "note/{id}?new={new}",
            arguments = listOf(
                navArgument("id") { type = NavType.LongType },
                navArgument("new") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            val id = entry.arguments!!.getLong("id")
            val isNew = entry.arguments!!.getBoolean("new")
            EditorScreen(viewModel { EditorViewModel(repository, id, isNew) }, onOpen = ::open, onClose = { close(entry) })
        }
    }

    val wanted by requested.collectAsState()
    LaunchedEffect(wanted) {
        wanted?.let {
            if (repository.note(it) != null) open(it, false)
            requested.value = null
        }
    }
}

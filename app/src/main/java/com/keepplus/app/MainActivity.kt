package com.keepplus.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.keepplus.app.data.NoteRepository
import com.keepplus.app.ui.EditorScreen
import com.keepplus.app.ui.EditorViewModel
import com.keepplus.app.ui.HomeScreen
import com.keepplus.app.ui.HomeViewModel
import com.keepplus.app.ui.KeepPlusTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repository = (application as KeepPlusApp).repository
        setContent { KeepPlusTheme { KeepPlusNavigation(repository) } }
    }
}

@Composable
fun KeepPlusNavigation(repository: NoteRepository) {
    val nav = rememberNavController()
    fun open(id: Long, isNew: Boolean) = nav.navigate("note/$id?new=$isNew")

    NavHost(nav, startDestination = "home") {
        composable("home") {
            HomeScreen(viewModel { HomeViewModel(repository) }, onOpen = ::open)
        }
        composable(
            "note/{id}?new={new}",
            arguments = listOf(
                navArgument("id") { type = NavType.LongType },
                navArgument("new") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { entry ->
            val id = entry.arguments!!.getLong("id")
            val isNew = entry.arguments!!.getBoolean("new")
            EditorScreen(
                viewModel { EditorViewModel(repository, id, isNew) },
                onOpen = ::open,
                // Only the note on top may close itself, so a double tap cannot pop two screens.
                onClose = { if (nav.currentBackStackEntry == entry) nav.popBackStack() },
            )
        }
    }
}

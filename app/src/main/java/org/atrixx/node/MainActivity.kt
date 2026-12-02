package org.atrixx.node

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.atrixx.node.ui.AtrixxTheme
import org.atrixx.node.ui.screens.CreateServerScreen
import org.atrixx.node.ui.screens.HomeScreen
import org.atrixx.node.ui.screens.PlayitScreen
import org.atrixx.node.ui.screens.ServerScreen
import org.atrixx.node.ui.screens.SettingsScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val graph = (application as AtrixxApp).graph
        setContent {
            AtrixxTheme {
                val nav = rememberNavController()
                NavHost(nav, startDestination = "home") {
                    composable("home") {
                        HomeScreen(graph,
                            onOpen = { nav.navigate("server/$it") },
                            onCreate = { nav.navigate("create") },
                            onPlayit = { nav.navigate("playit") },
                            onSettings = { nav.navigate("settings") })
                    }
                    composable("create") {
                        CreateServerScreen(graph, onBack = { nav.popBackStack() }, onCreated = {
                            nav.popBackStack(); nav.navigate("server/$it")
                        })
                    }
                    composable("server/{id}") { entry ->
                        val id = entry.arguments?.getString("id") ?: return@composable
                        ServerScreen(graph, id, onBack = { nav.popBackStack() }, onPlayit = { nav.navigate("playit") })
                    }
                    composable("playit") { PlayitScreen(graph, onBack = { nav.popBackStack() }) }
                    composable("settings") { SettingsScreen(graph, onBack = { nav.popBackStack() }) }
                }
            }
        }
    }
}

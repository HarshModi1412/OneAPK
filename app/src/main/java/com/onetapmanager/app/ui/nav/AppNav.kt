package com.onetapmanager.app.ui.nav

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.onetapmanager.app.data.AuthRepository
import com.onetapmanager.app.data.PrefsStore
import com.onetapmanager.app.ui.home.HomeScreen
import com.onetapmanager.app.ui.login.LoginScreen
import com.onetapmanager.app.ui.sales.SalesScreen

@Composable
fun AppNav() {
    val context = LocalContext.current
    val prefs = remember { PrefsStore(context) }
    val auth = remember { AuthRepository(prefs) }
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val startDestination = if (auth.isLoggedIn()) "home" else "login"
    val showBottomBar = currentRoute in listOf("home", "approvals", "account")

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
                BottomBar(
                    currentRoute = currentRoute,
                    onNavigate = { route ->
                        navController.navigate(route) {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable("login") {
                LoginScreen(
                    auth = auth,
                    onLoginSuccess = {
                        navController.navigate("home") {
                            popUpTo("login") { inclusive = true }
                        }
                    }
                )
            }

            composable("home") {
                HomeScreen(
                    email = auth.getEmail() ?: "",
                    onNavigateToModule = { module ->
                        navController.navigate(module)
                    }
                )
            }

            composable("approvals") {
                PlaceholderScreen("Approvals")
            }

            composable("account") {
                PlaceholderScreen("Account")
            }

            composable("sales") {
                SalesScreen(
                    email = auth.getEmail() ?: "",
                    onBack = { navController.popBackStack() }
                )
            }

            composable("supply") { PlaceholderScreen("Supply") }
            composable("products") { PlaceholderScreen("Products") }
            composable("orders") { PlaceholderScreen("Orders") }
            composable("complaints") { PlaceholderScreen("Complaints") }
            composable("marketing") { PlaceholderScreen("Marketing") }
        }
    }
}

@Composable
private fun PlaceholderScreen(name: String) {
    Text("$name — coming soon")
}

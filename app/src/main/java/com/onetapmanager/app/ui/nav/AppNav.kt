package com.onetapmanager.app.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.onetapmanager.app.data.AuthRepository
import com.onetapmanager.app.data.PrefsStore
import com.onetapmanager.app.ui.account.AccountScreen
import com.onetapmanager.app.ui.approvals.ApprovalsScreen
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
    val email = auth.getEmail() ?: ""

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
                    email = email,
                    onNavigateToModule = { module ->
                        navController.navigate(module)
                    }
                )
            }

            composable("approvals") {
                ApprovalsScreen(email = email)
            }

            composable("account") {
                AccountScreen(
                    prefs = prefs,
                    onLogout = {
                        navController.navigate("login") {
                            popUpTo(0) { inclusive = true }
                        }
                    }
                )
            }

            composable("sales") {
                SalesScreen(
                    email = email,
                    onBack = { navController.popBackStack() }
                )
            }

            // All module routes — placeholder until full screens are built
            val placeholderRoutes = listOf(
                "subcategory", "orders", "products", "inventory", "supply",
                "brand", "studio", "social", "site", "marketing",
                "review", "complaints", "strategy", "gst"
            )
            placeholderRoutes.forEach { route ->
                composable(route) {
                    ModulePlaceholder(
                        name = route.replaceFirstChar { it.uppercase() },
                        onBack = { navController.popBackStack() }
                    )
                }
            }
        }
    }
}

@Composable
private fun ModulePlaceholder(name: String, onBack: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "$name\nFull module coming soon",
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(32.dp)
        )
    }
}

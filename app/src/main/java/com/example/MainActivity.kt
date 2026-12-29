package com.example.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.ui.screens.CommandsScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.MappingScreen
import com.example.ui.screens.RedmiSetupScreen
import com.example.ui.screens.SavedScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.HandBotTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

@Serializable data object HomeRoute
@Serializable data object CommandsRoute
@Serializable data object MappingRoute
@Serializable data object SavedRoute
@Serializable data object SettingsRoute
@Serializable data object RedmiSetupRoute

private data class NavDestinationItem(
    val route: Any,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val TopLevelDestinations = listOf(
    NavDestinationItem(HomeRoute, R.string.nav_home, Icons.Filled.Home, Icons.Outlined.Home, "nav_home"),
    NavDestinationItem(CommandsRoute, R.string.nav_commands, Icons.Filled.Terminal, Icons.Outlined.Terminal, "nav_commands"),
    NavDestinationItem(MappingRoute, R.string.nav_mapping, Icons.Filled.SwapHoriz, Icons.Outlined.SwapHoriz, "nav_mapping"),
    NavDestinationItem(SavedRoute, R.string.nav_saved, Icons.Filled.Bookmark, Icons.Outlined.BookmarkBorder, "nav_saved"),
    NavDestinationItem(SettingsRoute, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings, "nav_settings")
)

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HandBotApp()
        }
    }
}

@Composable
fun HandBotApp(viewModel: MainViewModel = hiltViewModel()) {
    // Only themeMode is collected at the root so 1s 2FA/FloodWait ticks never recompose Scaffold or NavigationBar.
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.toastEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val navigateTo: (Any) -> Unit = remember(navController) {
        { route ->
            navController.navigate(route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    HandBotTheme(themeMode = themeMode) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavRail = maxWidth >= 600.dp

            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (!useNavRail) {
                        NavigationBar(windowInsets = WindowInsets.navigationBars) {
                            TopLevelDestinations.forEach { dest ->
                                val selected = currentDestination?.hasRoute(dest.route::class) == true
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTo(dest.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(dest.labelRes)) },
                                    modifier = Modifier.testTag(dest.testTag)
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useNavRail) {
                        NavigationRail {
                            TopLevelDestinations.forEach { dest ->
                                val selected = currentDestination?.hasRoute(dest.route::class) == true
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { navigateTo(dest.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = stringResource(dest.labelRes)
                                        )
                                    },
                                    label = { Text(stringResource(dest.labelRes)) },
                                    modifier = Modifier.testTag(dest.testTag)
                                )
                            }
                        }
                    }

                    // Snappy 120ms/90ms transitions for zero-lag tab switching.
                    NavHost(
                        navController = navController,
                        startDestination = HomeRoute,
                        enterTransition = { fadeIn(animationSpec = tween(durationMillis = 120)) },
                        exitTransition = { fadeOut(animationSpec = tween(durationMillis = 90)) },
                        popEnterTransition = { fadeIn(animationSpec = tween(durationMillis = 120)) },
                        popExitTransition = { fadeOut(animationSpec = tween(durationMillis = 90)) },
                        modifier = Modifier.weight(1f)
                    ) {
                        composable<HomeRoute> {
                            val settings by viewModel.settings.collectAsStateWithLifecycle()
                            val credentials by viewModel.credentials.collectAsStateWithLifecycle()
                            val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
                            val floodWaitSeconds by viewModel.floodWaitSeconds.collectAsStateWithLifecycle()
                            val bubbleState by viewModel.bubbleState.collectAsStateWithLifecycle()
                            val permissions by viewModel.permissions.collectAsStateWithLifecycle()
                            val totalSavedCount by viewModel.totalSavedCount.collectAsStateWithLifecycle()

                            HomeScreen(
                                settings = settings,
                                credentials = credentials,
                                connectionState = connectionState,
                                floodWaitSeconds = floodWaitSeconds,
                                bubbleState = bubbleState,
                                permissions = permissions,
                                savedCount = totalSavedCount,
                                onToggleBubble = viewModel::startOrStopBubble,
                                onRefreshPermissions = viewModel::refreshPermissions,
                                onSaveApiKeys = viewModel::saveApiKeysAndConnect,
                                onSubmitPhone = viewModel::submitPhone,
                                onSubmitCode = viewModel::submitCode,
                                onSubmitPassword = viewModel::submitPassword,
                                onLogout = viewModel::logoutTelegram,
                                onCopyChip = { chip -> viewModel.copyText(chip.label, chip.value) },
                                onNavigateToSettings = { navigateTo(SettingsRoute) },
                                onOpenRedmiSetup = { navController.navigate(RedmiSetupRoute) { launchSingleTop = true } }
                            )
                        }

                        composable<CommandsRoute> {
                            val settings by viewModel.settings.collectAsStateWithLifecycle()

                            CommandsScreen(
                                settings = settings,
                                onAddCommand = viewModel::addBotCommand,
                                onUpdateCommand = viewModel::updateBotCommand,
                                onDeleteCommand = viewModel::deleteBotCommand,
                                onMoveCommand = viewModel::moveBotCommand,
                                onSaveSpecialCommands = viewModel::updateSpecialCommands
                            )
                        }

                        composable<MappingRoute> {
                            val settings by viewModel.settings.collectAsStateWithLifecycle()

                            MappingScreen(
                                mappings = settings.fieldMappings,
                                onAddMapping = viewModel::addFieldMapping,
                                onUpdateMapping = viewModel::updateFieldMapping,
                                onDeleteMapping = viewModel::deleteFieldMapping,
                                onResetDefaults = viewModel::resetFieldMappings
                            )
                        }

                        composable<SavedRoute> {
                            val savedRecords by viewModel.savedRecords.collectAsStateWithLifecycle()
                            val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()

                            SavedScreen(
                                records = savedRecords,
                                searchQuery = searchQuery,
                                onSearchChange = viewModel::updateSearchQuery,
                                onCopyField = viewModel::copyText,
                                onCopyRecord = viewModel::copyRecord,
                                onCopyAllTsv = viewModel::copyAllAsTsv,
                                onDeleteRecord = viewModel::deleteRecord,
                                onClearAll = viewModel::clearAllRecords
                            )
                        }

                        composable<SettingsRoute> {
                            val settings by viewModel.settings.collectAsStateWithLifecycle()
                            val credentials by viewModel.credentials.collectAsStateWithLifecycle()
                            val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
                            val floodWaitSeconds by viewModel.floodWaitSeconds.collectAsStateWithLifecycle()
                            val permissions by viewModel.permissions.collectAsStateWithLifecycle()
                            val isBubbleRunning by remember(viewModel) {
                                viewModel.bubbleState.map { it.isRunning }
                            }.collectAsStateWithLifecycle(initialValue = viewModel.bubbleState.value.isRunning)

                            SettingsScreen(
                                settings = settings,
                                credentials = credentials,
                                connectionState = connectionState,
                                floodWaitSeconds = floodWaitSeconds,
                                isBubbleRunning = isBubbleRunning,
                                permissions = permissions,
                                onUpdateBotUsername = viewModel::updateBotUsername,
                                onUpdateThemeMode = viewModel::updateThemeMode,
                                onUpdateBubbleSize = viewModel::updateBubbleSizeDp,
                                onToggleBubble = viewModel::startOrStopBubble,
                                onRefreshPermissions = viewModel::refreshPermissions,
                                onSaveApiKeys = viewModel::saveApiKeysAndConnect,
                                onSubmitPhone = viewModel::submitPhone,
                                onSubmitCode = viewModel::submitCode,
                                onSubmitPassword = viewModel::submitPassword,
                                onLogout = viewModel::logoutTelegram,
                                onOpenRedmiSetup = { navController.navigate(RedmiSetupRoute) { launchSingleTop = true } }
                            )
                        }

                        composable<RedmiSetupRoute> {
                            val permissions by viewModel.permissions.collectAsStateWithLifecycle()

                            RedmiSetupScreen(
                                permissions = permissions,
                                onBack = { navController.popBackStack() },
                                onShowMessage = viewModel::showMessage
                            )
                        }
                    }
                }
            }
        }
    }
}

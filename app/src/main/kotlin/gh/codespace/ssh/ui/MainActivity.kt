package gh.codespace.ssh.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gh.codespace.ssh.ui.components.LaunchSplashOverlay
import gh.codespace.ssh.ui.screens.BootstrapScreen
import gh.codespace.ssh.ui.screens.CodespacesScreen
import gh.codespace.ssh.ui.screens.FileBridgeScreen
import gh.codespace.ssh.ui.screens.LoginScreen
import gh.codespace.ssh.ui.screens.TerminalScreen
import gh.codespace.ssh.ui.theme.CodespaceTheme
import gh.codespace.ssh.ui.theme.MonoFontFamily
import gh.codespace.ssh.viewmodel.CodespaceViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: CodespaceViewModel by viewModels()

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (savedInstanceState != null) {
            viewModel.markLaunchSplashCompleted()
        }

        setContent {
            CodespaceTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                var currentTab by rememberSaveable { mutableIntStateOf(0) }
                var showCreateDialog by rememberSaveable { mutableStateOf(false) }
                var showAccountSheet by rememberSaveable { mutableStateOf(false) }
                val snackbarHostState = remember { SnackbarHostState() }
                val lifecycleOwner = LocalLifecycleOwner.current

                LaunchedEffect(currentTab, showCreateDialog, showAccountSheet) {
                    if (currentTab != 0 || showCreateDialog || showAccountSheet) {
                        viewModel.markLaunchSplashCompleted()
                    }
                }

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            viewModel.refreshAllFilesPermissionState()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                LaunchedEffect(uiState.statusBanner, uiState.errorBanner) {
                    val msg = uiState.errorBanner ?: uiState.statusBanner
                    if (!msg.isNullOrBlank()) {
                        snackbarHostState.showSnackbar(msg)
                        viewModel.clearBanners()
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    when {
                        !uiState.bootstrap.isComplete -> {
                            Scaffold(
                                contentWindowInsets = WindowInsets.safeDrawing,
                                containerColor = MaterialTheme.colorScheme.background,
                                snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
                            ) { innerPadding ->
                                BootstrapScreen(
                                    state = uiState.bootstrap,
                                    onRetry = { viewModel.runBootstrapAndRestore(forceReinstall = true) },
                                    modifier = Modifier.padding(innerPadding)
                                )
                            }
                        }

                    !uiState.auth.isSignedIn -> {
                        Scaffold(
                            contentWindowInsets = WindowInsets.safeDrawing,
                            containerColor = MaterialTheme.colorScheme.background,
                            snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
                        ) { innerPadding ->
                            LoginScreen(
                                auth = uiState.auth,
                                isOnline = uiState.isOnline,
                                viewModel = viewModel,
                                modifier = Modifier.padding(innerPadding)
                            )
                        }
                    }

                    else -> {
                        BackHandler(enabled = currentTab != 0) {
                            currentTab = 0
                        }

                        val isTerminalFullScreen = currentTab == 1
                        val tabs = remember {
                            listOf(
                                Triple("Codespaces", Icons.Filled.Cloud, Icons.Outlined.Cloud),
                                Triple("Terminal", Icons.Filled.Terminal, Icons.Outlined.Terminal),
                                Triple("Files", Icons.Filled.FolderCopy, Icons.Outlined.FolderCopy)
                            )
                        }

                        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                            val useRail = maxWidth >= 600.dp

                            Scaffold(
                                contentWindowInsets = if (isTerminalFullScreen) {
                                    WindowInsets(0, 0, 0, 0)
                                } else {
                                    WindowInsets.safeDrawing
                                },
                                containerColor = MaterialTheme.colorScheme.background,
                                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                                topBar = {
                                    if (currentTab == 0) {
                                        TopAppBar(
                                            title = {
                                                val handle = uiState.auth.user?.login
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Text(
                                                        text = "Codespaces",
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    if (!handle.isNullOrBlank()) {
                                                        Text(
                                                            text = "@$handle",
                                                            fontFamily = MonoFontFamily,
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = MaterialTheme.colorScheme.primary,
                                                            maxLines = 1
                                                        )
                                                    }
                                                }
                                            },
                                            actions = {
                                                IconButton(
                                                    onClick = { viewModel.refreshCodespaces() },
                                                    enabled = !uiState.isLoadingCodespaces,
                                                    modifier = Modifier
                                                        .minimumInteractiveComponentSize()
                                                        .testTag("refresh_codespaces_button")
                                                ) {
                                                    if (uiState.isLoadingCodespaces) {
                                                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                                                    } else {
                                                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh codespaces")
                                                    }
                                                }
                                                IconButton(
                                                    onClick = {
                                                        viewModel.loadRepositoriesForCreation()
                                                        showCreateDialog = true
                                                    },
                                                    modifier = Modifier
                                                        .minimumInteractiveComponentSize()
                                                        .testTag("create_codespace_button")
                                                ) {
                                                    Icon(Icons.Filled.Add, contentDescription = "Create new codespace")
                                                }
                                                IconButton(
                                                    onClick = { showAccountSheet = true },
                                                    modifier = Modifier
                                                        .minimumInteractiveComponentSize()
                                                        .testTag("account_info_button")
                                                ) {
                                                    Icon(Icons.Filled.Info, contentDescription = "Account and runtime status")
                                                }
                                            },
                                            colors = TopAppBarDefaults.topAppBarColors(
                                                containerColor = MaterialTheme.colorScheme.surface,
                                                titleContentColor = MaterialTheme.colorScheme.onSurface
                                            )
                                        )
                                    }
                                },
                                bottomBar = {
                                    if (!useRail && !isTerminalFullScreen) {
                                        NavigationBar(
                                            containerColor = MaterialTheme.colorScheme.surface,
                                            tonalElevation = 0.dp,
                                            modifier = Modifier.height(68.dp)
                                        ) {
                                            tabs.forEachIndexed { index, (label, selectedIcon, unselectedIcon) ->
                                                NavigationBarItem(
                                                    selected = currentTab == index,
                                                    onClick = { currentTab = index },
                                                    icon = {
                                                        Icon(
                                                            if (currentTab == index) selectedIcon else unselectedIcon,
                                                            contentDescription = label
                                                        )
                                                    },
                                                    label = { Text(label) },
                                                    modifier = Modifier.testTag("nav_tab_$index")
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
                                    if (useRail && !isTerminalFullScreen) {
                                        NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                                            tabs.forEachIndexed { index, (label, selectedIcon, unselectedIcon) ->
                                                NavigationRailItem(
                                                    selected = currentTab == index,
                                                    onClick = { currentTab = index },
                                                    icon = {
                                                        Icon(
                                                            if (currentTab == index) selectedIcon else unselectedIcon,
                                                            contentDescription = label
                                                        )
                                                    },
                                                    label = { Text(label) },
                                                    modifier = Modifier.testTag("nav_rail_$index")
                                                )
                                            }
                                        }
                                    }

                                    AnimatedContent(
                                        targetState = currentTab,
                                        transitionSpec = {
                                            fadeIn(animationSpec = tween(180)) togetherWith fadeOut(animationSpec = tween(140))
                                        },
                                        label = "main_tab_transition",
                                        modifier = Modifier.weight(1f)
                                    ) { tab ->
                                        when (tab) {
                                            0 -> CodespacesScreen(
                                                uiState = uiState,
                                                viewModel = viewModel,
                                                showCreateDialog = showCreateDialog,
                                                onDismissCreateDialog = { showCreateDialog = false },
                                                onOpenCreateDialog = {
                                                    viewModel.loadRepositoriesForCreation()
                                                    showCreateDialog = true
                                                },
                                                showAccountSheet = showAccountSheet,
                                                onDismissAccountSheet = { showAccountSheet = false },
                                                onOpenTerminal = { currentTab = 1 },
                                                onOpenFiles = { currentTab = 2 }
                                            )
                                            1 -> TerminalScreen(
                                                uiState = uiState,
                                                snapshotFlow = viewModel.terminalSnapshot,
                                                viewModel = viewModel,
                                                onBack = { currentTab = 0 },
                                                onOpenCodespaces = { currentTab = 0 }
                                            )
                                            else -> FileBridgeScreen(
                                                uiState = uiState,
                                                viewModel = viewModel,
                                                onOpenCodespaces = { currentTab = 0 }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    }

                    if (!uiState.hasCompletedLaunchSplash && currentTab == 0 && !showCreateDialog && !showAccountSheet) {
                        LaunchSplashOverlay(
                            alignCenter = uiState.auth.isSignedIn || !uiState.bootstrap.isComplete,
                            onFinished = { viewModel.markLaunchSplashCompleted() }
                        )
                    }
                }
            }
        }
    }
}

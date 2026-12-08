package gh.codespace.ssh.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gh.codespace.ssh.ui.screens.BootstrapScreen
import gh.codespace.ssh.ui.screens.CodespacesScreen
import gh.codespace.ssh.ui.screens.FileBridgeScreen
import gh.codespace.ssh.ui.screens.LoginScreen
import gh.codespace.ssh.ui.screens.TerminalScreen
import gh.codespace.ssh.ui.theme.CodespaceTheme
import gh.codespace.ssh.viewmodel.CodespaceViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: CodespaceViewModel by viewModels()

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            CodespaceTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val termSnapshot by viewModel.terminalSnapshot.collectAsStateWithLifecycle()
                var currentTab by rememberSaveable { mutableIntStateOf(0) }
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(uiState.statusBanner, uiState.errorBanner) {
                    val msg = uiState.errorBanner ?: uiState.statusBanner
                    if (!msg.isNullOrBlank()) {
                        snackbarHostState.showSnackbar(msg)
                        viewModel.clearBanners()
                    }
                }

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
                                viewModel = viewModel,
                                modifier = Modifier.padding(innerPadding)
                            )
                        }
                    }

                    else -> {
                        BackHandler(enabled = currentTab != 0) {
                            currentTab = 0
                        }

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
                                contentWindowInsets = WindowInsets.safeDrawing,
                                containerColor = MaterialTheme.colorScheme.background,
                                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                                topBar = {
                                    TopAppBar(
                                        title = {
                                            val activeRepo = uiState.activeSession?.repoShortName
                                            Text(
                                                text = when (currentTab) {
                                                    0 -> "Codespaces"
                                                    1 -> if (activeRepo != null) "Terminal • $activeRepo" else "Terminal"
                                                    else -> if (activeRepo != null) "Files • $activeRepo" else "Files (SFTP)"
                                                }
                                            )
                                        },
                                        colors = TopAppBarDefaults.topAppBarColors(
                                            containerColor = MaterialTheme.colorScheme.background,
                                            titleContentColor = MaterialTheme.colorScheme.onBackground
                                        )
                                    )
                                },
                                bottomBar = {
                                    if (!useRail) {
                                        NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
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
                                    if (useRail) {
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

                                    when (currentTab) {
                                        0 -> CodespacesScreen(
                                            uiState = uiState,
                                            viewModel = viewModel,
                                            onOpenTerminal = { currentTab = 1 },
                                            onOpenFiles = { currentTab = 2 }
                                        )
                                        1 -> TerminalScreen(
                                            uiState = uiState,
                                            snapshot = termSnapshot,
                                            viewModel = viewModel,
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
        }
    }
}

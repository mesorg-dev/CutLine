package com.cutline.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.cutline.app.data.ProjectRepository
import com.cutline.app.logging.CutlineLogger
import com.cutline.app.ui.screens.EditorScreen
import com.cutline.app.ui.screens.LogsSheet
import com.cutline.app.ui.screens.NewProjectSheet
import com.cutline.app.ui.screens.ProjectsScreen
import com.cutline.app.ui.theme.CutlineTheme
import uniffi.cutline_ffi.FfiProjectMeta

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CutlineLogger.init(this)
        enableEdgeToEdge()
        setContent {
            CutlineTheme {
                CutlineApp()
            }
        }
    }
}

@Composable
private fun CutlineApp() {
    val context = LocalContext.current
    val repository = remember(context) { ProjectRepository(context.applicationContext) }

    val coreVersion = remember(repository) { repository.getCoreVersion() }
    val presets = remember(repository) { repository.getResolutionPresets() }

    var projects by remember(repository) { mutableStateOf(repository.loadProjects()) }
    var activeProject by remember { mutableStateOf<FfiProjectMeta?>(null) }
    var showNewProjectSheet by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }

    var hasUnreadCrash by remember { mutableStateOf(CutlineLogger.hasUnreadCrash()) }
    var logsInitialTab by remember { mutableIntStateOf(0) }
    var showLogsSheet by remember { mutableStateOf(false) }

    val opened = activeProject
    if (opened != null) {
        EditorScreen(
            projectId = opened.id,
            repository = repository,
            onOpenLogs = {
                logsInitialTab = 1
                showLogsSheet = true
            },
            onBack = {
                activeProject = null
                projects = repository.loadProjects()
            },
        )
    } else {
        ProjectsScreen(
            coreVersion = coreVersion,
            projects = projects,
            hasUnreadCrash = hasUnreadCrash,
            onDismissCrashBanner = {
                CutlineLogger.markCrashAsRead()
                hasUnreadCrash = false
            },
            onOpenCrashLog = {
                CutlineLogger.markCrashAsRead()
                hasUnreadCrash = false
                logsInitialTab = 0
                showLogsSheet = true
            },
            onOpenLogsClick = {
                logsInitialTab = if (hasUnreadCrash) 0 else 1
                hasUnreadCrash = false
                showLogsSheet = true
            },
            onNewProjectClick = {
                createError = null
                showNewProjectSheet = true
            },
            onOpenProject = { project ->
                CutlineLogger.i("Project", "Opening project id=${project.id} name=${project.name}")
                activeProject = project
            },
            onDeleteProject = { project ->
                CutlineLogger.i("Project", "Deleting project id=${project.id}")
                repository.deleteProject(project.id)
                projects = repository.loadProjects()
            },
        )
    }

    if (showLogsSheet) {
        LogsSheet(
            initialTab = logsInitialTab,
            onDismiss = {
                showLogsSheet = false
                hasUnreadCrash = CutlineLogger.hasUnreadCrash()
            },
        )
    }

    if (showNewProjectSheet) {
        NewProjectSheet(
            presets = presets,
            errorMessage = createError,
            onDismiss = {
                showNewProjectSheet = false
                createError = null
            },
            onCreateProject = { name, width, height, fps, proxy ->
                repository.createAndSaveProject(name, width, height, fps, proxy)
                    .onSuccess { created ->
                        projects = repository.loadProjects()
                        showNewProjectSheet = false
                        createError = null
                        activeProject = created
                    }
                    .onFailure { err ->
                        createError = err.message ?: "Не удалось создать проект"
                    }
            },
        )
    }
}

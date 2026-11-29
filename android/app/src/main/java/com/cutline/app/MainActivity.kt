package com.cutline.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.cutline.app.data.ProjectRepository
import com.cutline.app.ui.screens.EditorPlaceholderScreen
import com.cutline.app.ui.screens.NewProjectSheet
import com.cutline.app.ui.screens.ProjectsScreen
import com.cutline.app.ui.theme.CutlineTheme
import uniffi.cutline_ffi.FfiProjectMeta

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

    val opened = activeProject
    if (opened != null) {
        BackHandler {
            activeProject = null
            projects = repository.loadProjects()
        }
        val bitrateEstimate = remember(opened) {
            repository.getRecommendedBitrates(opened)
        }
        EditorPlaceholderScreen(
            project = opened,
            bitrateEstimate = bitrateEstimate,
            onBack = {
                activeProject = null
                projects = repository.loadProjects()
            },
        )
    } else {
        ProjectsScreen(
            coreVersion = coreVersion,
            projects = projects,
            onNewProjectClick = {
                createError = null
                showNewProjectSheet = true
            },
            onOpenProject = { project ->
                activeProject = project
            },
            onDeleteProject = { project ->
                repository.deleteProject(project.id)
                projects = repository.loadProjects()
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

package com.siam.dossierai.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.viewmodel.compose.viewModel
import com.siam.dossierai.ui.research.ResearchWorkspaceScreen
import com.siam.dossierai.ui.research.ResearchWorkspaceViewModel

enum class AppDestination(val label: String) {
    DIAGNOSTICS("Diagnostics"),
    RESEARCH("Research")
}

@Composable
fun DossierAppRoot(
    dossierViewModel: DossierViewModel = viewModel(),
    researchViewModel: ResearchWorkspaceViewModel = viewModel()
) {
    var selectedDestination by rememberSaveable { mutableStateOf(AppDestination.DIAGNOSTICS) }
    val saveableStateHolder = rememberSaveableStateHolder()
    val destinationContentInsets = WindowInsets.safeDrawing.only(
        WindowInsetsSides.Top + WindowInsetsSides.Horizontal
    )

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when (selectedDestination) {
                AppDestination.DIAGNOSTICS -> {
                    saveableStateHolder.SaveableStateProvider(AppDestination.DIAGNOSTICS.name) {
                        DossierScreen(
                            viewModel = dossierViewModel,
                            contentWindowInsets = destinationContentInsets
                        )
                    }
                }

                AppDestination.RESEARCH -> {
                    saveableStateHolder.SaveableStateProvider(AppDestination.RESEARCH.name) {
                        ResearchWorkspaceScreen(
                            viewModel = researchViewModel,
                            contentWindowInsets = destinationContentInsets
                        )
                    }
                }
            }
        }

        NavigationBar(
            modifier = Modifier.testTag("app_destination_bar")
        ) {
            NavigationBarItem(
                selected = selectedDestination == AppDestination.DIAGNOSTICS,
                onClick = { selectedDestination = AppDestination.DIAGNOSTICS },
                icon = {
                    Icon(
                        imageVector = Icons.Outlined.PictureAsPdf,
                        contentDescription = null
                    )
                },
                label = {
                    Text(
                        text = AppDestination.DIAGNOSTICS.label,
                        maxLines = 1,
                        softWrap = false
                    )
                },
                modifier = Modifier.testTag("nav_diagnostics")
            )
            NavigationBarItem(
                selected = selectedDestination == AppDestination.RESEARCH,
                onClick = { selectedDestination = AppDestination.RESEARCH },
                icon = {
                    Icon(
                        imageVector = Icons.Outlined.Science,
                        contentDescription = null
                    )
                },
                label = {
                    Text(
                        text = AppDestination.RESEARCH.label,
                        maxLines = 1,
                        softWrap = false
                    )
                },
                modifier = Modifier.testTag("nav_research")
            )
        }
    }
}

package io.github.gprot42.trupost.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.gprot42.trupost.core.designsystem.component.LargeTitle
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer

/** Every library the app ships with and its licence, generated from the build's dependencies. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicencesRoute(onBack: () -> Unit) {
    Scaffold(
        containerColor = MailTheme.colors.paper,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onBack) { Icon(MailIcons.Back, stringResource(R.string.settings_back)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MailTheme.colors.paper),
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            LargeTitle(stringResource(R.string.settings_licences))
            LibrariesContainer(Modifier.fillMaxSize())
        }
    }
}

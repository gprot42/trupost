package com.example.mail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import com.example.mail.core.designsystem.component.EmptyState
import com.example.mail.core.designsystem.icon.MailIcons
import com.example.mail.core.designsystem.theme.MailTheme

/** Covers everything while the app is locked. No mail content is composed behind it. */
@Composable
fun LockScreen(onUnlock: () -> Unit) {
    Box(Modifier.fillMaxSize().background(MailTheme.colors.paper), contentAlignment = Alignment.Center) {
        EmptyState(
            icon = MailIcons.ShieldCheck,
            title = stringResource(R.string.lock_title),
            body = stringResource(R.string.lock_body),
            action = { Button(onClick = onUnlock) { Text(stringResource(R.string.lock_unlock)) } },
        )
    }
}

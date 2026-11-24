package com.example.mail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.example.mail.core.designsystem.component.EmptyState
import com.example.mail.core.designsystem.icon.MailIcons
import com.example.mail.core.designsystem.theme.MailTheme

/** Detail pane placeholder on wide screens before a conversation is picked. */
@Composable
fun NoConversationSelected() {
    Box(Modifier.fillMaxSize().background(MailTheme.colors.paper), contentAlignment = Alignment.Center) {
        EmptyState(MailIcons.Inbox, stringResource(R.string.pane_empty_title), stringResource(R.string.pane_empty_body))
    }
}

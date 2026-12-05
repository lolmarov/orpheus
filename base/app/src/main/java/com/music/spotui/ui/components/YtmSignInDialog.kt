package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.myspoti.engine.R
import app.myspoti.ytmusic.Ytm
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.YouTubeMusicBadge

/**
 * Full-screen WebView sign-in for YouTube Music (`music.youtube.com` + Google sign-in),
 * capturing `SAPISID` cookies into the `ytmusic` profile via [YtmSessionManager].
 */
@Composable
fun YtmSignInDialog(onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusColors.Background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.ytm_sign_in_close),
                        tint = OrpheusColors.TextPrimary,
                    )
                }
                YouTubeMusicBadge(modifier = Modifier.size(22.dp))
                Text(
                    text = stringResource(R.string.ytm_sign_in_title),
                    color = OrpheusColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                factory = { ctx ->
                    YtmSessionManager.host.signInView(
                        activity = ctx,
                        signInUrl = Ytm.SIGN_IN_URL,
                        finished = Ytm::signInDone,
                        signedIn = Ytm::signedIn,
                    ) { ok ->
                        YtmSessionManager.onSignInFinished(ok)
                        onDismiss()
                    }
                },
                onRelease = { it.destroy() },
            )
        }
    }
}

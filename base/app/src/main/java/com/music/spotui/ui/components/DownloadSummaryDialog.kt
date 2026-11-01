package com.music.spotui.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText

/**
 * How the last batch of downloads ended: how many songs were saved and how many were not.
 *
 * A download run of forty songs used to finish in silence — the failed badges sat in the list
 * and nothing said the batch was over. This says it once, after the last song, and only when
 * there was a batch at all.
 */
@Composable
fun DownloadSummaryDialog() {
    val summary by OfflineDownloader.runSummary.collectAsState()
    val s = summary ?: return
    AlertDialog(
        onDismissRequest = { OfflineDownloader.takeRunSummary() },
        containerColor = com.music.spotui.ui.theme.tone(0xFF282828),
        shape = RoundedCornerShape(20.dp),
        title = {
            Text(stringResource(R.string.download_summary_title), color = AppText, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        },
        text = {
            Text(
                if (s.failed == 0) {
                    stringResource(R.string.download_summary_all, s.done)
                } else {
                    stringResource(R.string.download_summary_part, s.done, s.failed)
                },
                color = AppMuted, fontSize = 15.sp,
            )
        },
        confirmButton = {
            TextButton(onClick = { OfflineDownloader.takeRunSummary() }) {
                Text(stringResource(R.string.download_summary_ok), color = AppAccent, fontWeight = FontWeight.SemiBold)
            }
        },
    )
}

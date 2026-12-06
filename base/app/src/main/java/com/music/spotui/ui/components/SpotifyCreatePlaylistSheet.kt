package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.OrpheusColors

/**
 * Clean Spotify playlist creation bottom sheet opened from the Spotify `Create (+)` tab.
 * Lets the user set the playlist name and privacy (Private / Public), creates the playlist via
 * the Spotify API, and opens it directly — with no AI DJ coupling.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpotifyCreatePlaylistSheet(
    navController: NavController,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val defaultName = stringResource(R.string.my_playlist)
    var name by remember { mutableStateOf(defaultName) }
    var isPrivate by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }

    val spotifyGreen = OrpheusColors.SpotifyBrand
    val sheetBg = Color(0xFF1E1E1E)
    val fieldBg = Color(0xFF282828)
    val muted = Color(0xFFB3B3B3)

    LookSheet(
        onDismissRequest = { if (!creating) onDismiss() },
        sheetState = sheetState,
        containerColor = sheetBg,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Text(
                text = stringResource(R.string.create_playlist_sheet_title),
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(16.dp))

            OutlinedTextField(
                value = name,
                onValueChange = { if (!creating) name = it },
                singleLine = true,
                enabled = !creating,
                label = { Text(stringResource(R.string.create_playlist_name_label)) },
                trailingIcon = {
                    if (name.isNotEmpty() && !creating) {
                        IconButton(onClick = { name = "" }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = null,
                                tint = muted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = fieldBg,
                    unfocusedContainerColor = fieldBg,
                    disabledContainerColor = fieldBg,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    disabledTextColor = muted,
                    cursorColor = spotifyGreen,
                    focusedBorderColor = spotifyGreen,
                    unfocusedBorderColor = Color(0xFF3E3E3E),
                    focusedLabelColor = spotifyGreen,
                    unfocusedLabelColor = muted,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(14.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(fieldBg)
                    .clickable(enabled = !creating) { isPrivate = !isPrivate }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Icon(
                    imageVector = if (isPrivate) Icons.Outlined.Lock else Icons.Outlined.Public,
                    contentDescription = null,
                    tint = if (isPrivate) spotifyGreen else muted,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.create_playlist_private_title),
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(
                            if (isPrivate) R.string.create_playlist_private_subtitle
                            else R.string.create_playlist_public_subtitle,
                        ),
                        color = muted,
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = isPrivate,
                    onCheckedChange = { if (!creating) isPrivate = it },
                    enabled = !creating,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.Black,
                        checkedTrackColor = spotifyGreen,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color(0xFF484848),
                        uncheckedBorderColor = Color.Transparent,
                    ),
                )
            }

            Spacer(Modifier.height(20.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(
                    onClick = onDismiss,
                    enabled = !creating,
                ) {
                    Text(
                        text = stringResource(R.string.add_to_playlist_button_cancel),
                        color = muted,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Button(
                    enabled = name.isNotBlank() && !creating,
                    onClick = {
                        val trimmed = name.trim()
                        if (trimmed.isBlank()) return@Button
                        creating = true
                        SpotifySync.createPlaylist(
                            context = context,
                            name = trimmed,
                            isPrivate = isPrivate,
                        ) { createdId ->
                            creating = false
                            if (createdId != null) {
                                onDismiss()
                                navController.navigate(playlistRoute(createdId, trimmed))
                            }
                        }
                    },
                    shape = RoundedCornerShape(24.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = spotifyGreen,
                        contentColor = Color.Black,
                        disabledContainerColor = spotifyGreen.copy(alpha = 0.35f),
                        disabledContentColor = Color.Black.copy(alpha = 0.6f),
                    ),
                    modifier = Modifier.height(44.dp),
                ) {
                    if (creating) {
                        CircularProgressIndicator(
                            color = Color.Black,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.create_playlist_create_button),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

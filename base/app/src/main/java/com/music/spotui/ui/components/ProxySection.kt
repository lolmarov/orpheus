package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.host.android.ProxyGate
import app.myspoti.host.android.ProxySettings
import app.myspoti.engine.R
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import android.widget.Toast

/**
 * The app's own way out: its proxy, instead of the phone's single VPN slot.
 *
 * Everything goes through a small bridge the app runs on `127.0.0.1`, which speaks SOCKS5 or an
 * HTTP proxy upstream and carries the login the page cannot (`ProxyGate`). Music services are
 * fetched directly: they are not blocked, and a tunnel only makes a download slower.
 */
@Composable
fun ProxySection() {
    val context = LocalContext.current
    val cfg = remember { ProxyGate.current ?: run { ProxyGate.init(context); ProxyGate.current } }
    if (cfg == null) return

    var enabled by remember { mutableStateOf(cfg.enabled) }
    var type by remember { mutableStateOf(cfg.type) }
    var host by remember { mutableStateOf(cfg.host) }
    var port by remember { mutableStateOf(cfg.port.toString()) }
    var user by remember { mutableStateOf(cfg.user) }
    // The password is never shown back, only replaced.
    var password by remember { mutableStateOf("") }
    var hasPassword by remember { mutableStateOf(cfg.password.isNotEmpty()) }
    var savedEnabled by remember { mutableStateOf(cfg.enabled) }
    var savedType by remember { mutableStateOf(cfg.type) }
    var savedHost by remember { mutableStateOf(cfg.host) }
    var savedPort by remember { mutableStateOf(cfg.port.toString()) }
    var savedUser by remember { mutableStateOf(cfg.user) }
    val dirty = enabled != savedEnabled ||
        type != savedType ||
        host != savedHost ||
        port != savedPort ||
        user != savedUser ||
        password.isNotEmpty()

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = AppText, unfocusedTextColor = AppText,
        focusedBorderColor = AppAccent, unfocusedBorderColor = tone(0xFF3A3A3A),
        cursorColor = AppAccent, focusedLabelColor = AppAccent, unfocusedLabelColor = AppMuted,
    )

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.proxy_title), color = AppText, fontSize = 16.sp)
                Text(stringResource(R.string.proxy_detail), color = AppMuted, fontSize = 13.sp)
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = enabled, onCheckedChange = { enabled = it },
                colors = SwitchDefaults.colors(checkedTrackColor = AppAccent),
            )
        }

        if (enabled) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProxyTypeChip(stringResource(R.string.proxy_socks5), type == ProxySettings.Type.SOCKS5) {
                    type = ProxySettings.Type.SOCKS5; if (port == "1080") port = "1080"
                }
                ProxyTypeChip(stringResource(R.string.proxy_http), type == ProxySettings.Type.HTTP) {
                    type = ProxySettings.Type.HTTP; if (port == "1080") port = "8080"
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = host, onValueChange = { host = it }, label = { Text(stringResource(R.string.proxy_host)) },
                singleLine = true, colors = fieldColors, modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = port, onValueChange = { port = it.filter(Char::isDigit).take(5) },
                label = { Text(stringResource(R.string.proxy_port)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = fieldColors, modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = user, onValueChange = { user = it },
                label = { Text(stringResource(R.string.proxy_user)) }, singleLine = true,
                colors = fieldColors, modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it; hasPassword = hasPassword || it.isNotEmpty() },
                label = { Text(stringResource(if (hasPassword) R.string.proxy_password_set else R.string.proxy_password)) },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                colors = fieldColors, modifier = Modifier.fillMaxWidth(),
            )
        }

        if (enabled || dirty) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = {
                    cfg.enabled = enabled
                    cfg.type = type
                    cfg.host = host
                    cfg.port = port.toIntOrNull() ?: if (type == ProxySettings.Type.SOCKS5) 1080 else 8080
                    cfg.user = user
                    if (password.isNotEmpty()) {
                        cfg.password = password
                        password = ""
                    }
                    ProxyGate.init(context)
                    ProxyGate.refresh(context)
                    savedEnabled = enabled
                    savedType = type
                    savedHost = host
                    savedPort = port
                    savedUser = user
                    val msg = when {
                        !enabled -> R.string.proxy_saved_off
                        !cfg.usable -> R.string.proxy_saved_incomplete
                        else -> R.string.proxy_saved_on
                    }
                    Toast.makeText(context, context.getString(msg), Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.proxy_apply), color = AppAccent, fontWeight = FontWeight.Medium) }
            }
        }
    }
}

@Composable
private fun ProxyTypeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) Color.Black else AppText,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .background(if (selected) AppAccent else tone(0xFF2A2A2A), RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

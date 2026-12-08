package com.music.spotui.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.ai.AiConfig
import com.music.spotui.ai.AiConfigStore
import com.music.spotui.ai.AiProvider
import com.music.spotui.ai.LlmClient
import com.music.spotui.ai.LlmHttpException
import com.music.spotui.ai.LlmModelInfo
import com.music.spotui.ui.components.bottomBarsSpace
import com.music.spotui.ui.components.pressable
import com.music.spotui.ui.theme.OrpheusColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Screen 09: AI DJ universal BYOK API settings & dynamic `/models` picker.
 *
 * Supports DeepSeek, Gemini (OpenAI-compat), OpenAI, and arbitrary Custom OpenAI-compatible URLs.
 * Automatically calls `GET /models` when URL/key are provided and filters models live by search query.
 */
@Composable
fun SettingsAiApiScreen(
    onBack: () -> Unit,
    llmClient: LlmClient = LlmClient.shared,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved = remember { AiConfigStore.current(ctx) }

    var providerId by rememberSaveable { mutableStateOf(saved.provider.id) }
    val provider = AiProvider.fromId(providerId)

    var baseUrl by rememberSaveable { mutableStateOf(saved.baseUrl) }
    var apiKey by rememberSaveable { mutableStateOf(saved.apiKey) }
    var showApiKey by rememberSaveable { mutableStateOf(false) }
    var selectedModelId by rememberSaveable { mutableStateOf(saved.modelId) }
    var modelSearch by rememberSaveable { mutableStateOf("") }

    var models by remember { mutableStateOf<List<LlmModelInfo>>(emptyList()) }
    var loadingModels by remember { mutableStateOf(false) }
    var isOfflineFallback by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var manualTrigger by remember { mutableStateOf(false) }

    val filteredModels = remember(models, modelSearch) {
        LlmClient.filterModels(models, modelSearch)
    }

    suspend fun runFetch(url: String, key: String, activeProvider: AiProvider) {
        val cleanUrl = LlmClient.normalizeBaseUrl(url)
        if (!(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://"))) {
            loadingModels = false
            return
        }
        loadingModels = true
        errorMessage = null
        isOfflineFallback = false

        val result = llmClient.fetchModels(cleanUrl, key)
        loadingModels = false
        result.onSuccess { fetched ->
            models = fetched
            isOfflineFallback = false
            errorMessage = null
            if (fetched.isNotEmpty() && fetched.none { it.id == selectedModelId }) {
                val preferred = activeProvider.defaultModel
                selectedModelId = fetched.firstOrNull { it.id == preferred }?.id ?: fetched.first().id
            }
        }.onFailure { err ->
            errorMessage = err.message ?: "Не удалось загрузить модели"
            if (err !is LlmHttpException) {
                val hints = LlmClient.offlineFallbackHints(activeProvider)
                if (hints.isNotEmpty()) {
                    models = hints
                    isOfflineFallback = true
                } else {
                    models = emptyList()
                }
            } else {
                models = emptyList()
            }
        }
    }

    // Auto-fetch `/models` whenever valid Base URL + API key are entered or refreshed.
    LaunchedEffect(baseUrl, apiKey, providerId, reloadNonce) {
        val cleanUrl = LlmClient.normalizeBaseUrl(baseUrl)
        val cleanKey = apiKey.trim()
        val hasValidUrl = cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")
        val readyToAutoFetch = hasValidUrl && (cleanKey.length >= 4 || (provider == AiProvider.CUSTOM && cleanUrl.length >= 10))
        if (readyToAutoFetch || manualTrigger) {
            if (!manualTrigger) delay(480)
            manualTrigger = false
            runFetch(cleanUrl, cleanKey, provider)
        } else {
            loadingModels = false
            errorMessage = null
            isOfflineFallback = false
            models = emptyList()
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = OrpheusColors.SurfaceRaised,
        unfocusedContainerColor = OrpheusColors.SurfaceRaised,
        focusedBorderColor = OrpheusColors.AccentCoral,
        unfocusedBorderColor = OrpheusColors.HairlineBorder,
        focusedTextColor = OrpheusColors.TextPrimary,
        unfocusedTextColor = OrpheusColors.TextPrimary,
        cursorColor = OrpheusColors.AccentCoral,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OrpheusColors.Background)
            .statusBarsPadding()
            .imePadding(),
    ) {
        // Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.accessibility_navigate_back),
                    tint = OrpheusColors.TextPrimary,
                )
            }
            Text(
                text = stringResource(R.string.ai_api_screen_title),
                color = OrpheusColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Text(
                text = "Собирает подборки и живые потоки треков по твоему запросу и настроению.",
                color = OrpheusColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(top = 2.dp, bottom = 16.dp),
            )
            Text(
                text = stringResource(R.string.ai_api_provider_label),
                color = OrpheusColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
            )

            // 4 provider presets
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                AiProvider.entries.forEach { item ->
                    val selected = item == provider
                    val label = if (item == AiProvider.CUSTOM) {
                        stringResource(R.string.ai_api_provider_custom)
                    } else {
                        item.displayName
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (selected) OrpheusColors.AccentCoral else OrpheusColors.Surface)
                            .then(
                                if (!selected) Modifier.border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(20.dp))
                                else Modifier,
                            )
                            .pressable(0.95f) {
                                if (provider != item) {
                                    providerId = item.id
                                    modelSearch = ""
                                    errorMessage = null
                                    models = emptyList()
                                    baseUrl = if (item == AiProvider.CUSTOM) {
                                        if (AiProvider.entries.any { it != AiProvider.CUSTOM && it.defaultBaseUrl == baseUrl.trim() }) "" else baseUrl
                                    } else {
                                        item.defaultBaseUrl
                                    }
                                    selectedModelId = item.defaultModel
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(
                            text = label,
                            color = if (selected) Color.White else OrpheusColors.TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Base URL & API key card
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(OrpheusColors.Surface)
                    .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(16.dp))
                    .padding(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.ai_api_base_url_label),
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = "https://api.your-endpoint.com/v1",
                                color = OrpheusColors.TextMuted,
                                fontSize = 13.sp,
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.ai_api_key_label),
                        color = OrpheusColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = "sk-...",
                                color = OrpheusColors.TextMuted,
                                fontSize = 13.sp,
                            )
                        },
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = stringResource(
                                        if (showApiKey) R.string.ai_api_key_hide else R.string.ai_api_key_show,
                                    ),
                                    tint = OrpheusColors.TextSecondary,
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // `/models` fetch status bar
            val statusBg = when {
                loadingModels -> OrpheusColors.SurfaceRaised
                errorMessage != null && isOfflineFallback -> Color(0xFF1E1A14)
                errorMessage != null -> Color(0xFF261419)
                models.isNotEmpty() -> Color(0xFF111B16)
                else -> OrpheusColors.Surface
            }
            val statusColor = when {
                loadingModels -> OrpheusColors.TextSecondary
                errorMessage != null && isOfflineFallback -> Color(0xFFFBBF24)
                errorMessage != null -> Color(0xFFF06277)
                models.isNotEmpty() -> Color(0xFF4ADE80)
                else -> OrpheusColors.TextSecondary
            }
            val statusText = when {
                loadingModels -> stringResource(R.string.ai_api_loading_models)
                errorMessage != null && isOfflineFallback ->
                    "${stringResource(R.string.ai_api_models_offline, models.size)} · $errorMessage"
                errorMessage != null -> errorMessage.orEmpty()
                models.isNotEmpty() -> "✓ ${stringResource(R.string.ai_api_models_loaded, models.size)}"
                else -> "Введите Base URL и API-ключ для загрузки /models"
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(statusBg)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (loadingModels) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = OrpheusColors.AccentCoral,
                        )
                    }
                    Text(
                        text = statusText,
                        color = statusColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = !loadingModels) {
                            manualTrigger = true
                            reloadNonce++
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.ai_api_refresh_models),
                        tint = OrpheusColors.TextSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.size(4.dp))
                    Text(
                        text = stringResource(R.string.ai_api_refresh_models),
                        color = OrpheusColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            // Model picker + live search
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
            ) {
                Text(
                    text = stringResource(R.string.ai_api_model_picker_label),
                    color = OrpheusColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (models.isNotEmpty()) {
                    val countLabel = if (modelSearch.isBlank()) {
                        "${models.size}"
                    } else {
                        "${filteredModels.size} / ${models.size}"
                    }
                    Text(
                        text = countLabel,
                        color = OrpheusColors.TextMuted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(OrpheusColors.Surface)
                    .border(1.dp, OrpheusColors.HairlineBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp),
            ) {
                OutlinedTextField(
                    value = modelSearch,
                    onValueChange = { modelSearch = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.ai_api_model_search_hint),
                            color = OrpheusColors.TextMuted,
                            fontSize = 13.sp,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = OrpheusColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    trailingIcon = {
                        if (modelSearch.isNotEmpty()) {
                            IconButton(onClick = { modelSearch = "" }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = null,
                                    tint = OrpheusColors.TextSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (filteredModels.isEmpty()) {
                    Text(
                        text = stringResource(R.string.ai_api_models_empty),
                        color = OrpheusColors.TextMuted,
                        fontSize = 12.5.sp,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                    // Allow manual model entry when offline or custom proxy omits `/models`.
                    OutlinedTextField(
                        value = selectedModelId,
                        onValueChange = { selectedModelId = it },
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = "ID модели (например, deepseek-chat)",
                                color = OrpheusColors.TextMuted,
                                fontSize = 13.sp,
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        filteredModels.forEach { model ->
                            val selected = selectedModelId == model.id
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (selected) Color(0xFF1E2436) else Color(0xFF171B28))
                                    .then(
                                        if (selected) {
                                            Modifier.border(
                                                1.dp,
                                                OrpheusColors.AccentCoral.copy(alpha = 0.5f),
                                                RoundedCornerShape(12.dp),
                                            )
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .clickable { selectedModelId = model.id }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 10.dp),
                                ) {
                                    Text(
                                        text = model.id,
                                        color = OrpheusColors.TextPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (model.description.isNotBlank()) {
                                        Text(
                                            text = model.description,
                                            color = OrpheusColors.TextSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(if (selected) OrpheusColors.AccentCoral else OrpheusColors.Surface)
                                        .then(
                                            if (!selected) Modifier.border(1.5.dp, Color(0xFF353D54), CircleShape)
                                            else Modifier,
                                        ),
                                ) {
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(13.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Button(
                onClick = {
                    val savedConfig = AiConfigStore.save(
                        ctx,
                        AiConfig(
                            provider = provider,
                            baseUrl = baseUrl,
                            apiKey = apiKey,
                            modelId = selectedModelId,
                        ),
                    )
                    val toastModel = savedConfig.modelId.ifBlank { savedConfig.provider.displayName }
                    Toast.makeText(
                        ctx,
                        ctx.getString(R.string.ai_api_saved_toast, toastModel),
                        Toast.LENGTH_SHORT,
                    ).show()
                    onBack()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = OrpheusColors.AccentCoral,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                Text(
                    text = stringResource(R.string.ai_api_save_button),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }

            Spacer(Modifier.height(bottomBarsSpace() + 20.dp))
            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

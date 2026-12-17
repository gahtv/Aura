package com.hans.aura.ui.search

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.R
import com.hans.aura.ui.common.AuraTextField
import com.hans.aura.ui.common.FocusRuntime
import com.hans.aura.ui.common.contextMenuKeys
import com.hans.aura.ui.theme.Accent
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.SurfaceHigh
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary

@Composable
internal fun rememberVoiceSearch(
    onSpokenQuery: (String) -> Unit,
    onUnavailable: () -> Unit
): () -> Unit {
    val context = LocalContext.current
    val voicePrompt = stringResource(R.string.search_voice_prompt)
    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spoken = if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.trim()
        } else null
        if (!spoken.isNullOrBlank()) {
            onSpokenQuery(spoken)
        } else {
            Log.d("AURA_SEARCH", "voice=unavailable")
            onUnavailable()
        }
    }
    return {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_PROMPT, voicePrompt)
        }
        val resolvable = runCatching {
            context.packageManager.resolveActivity(intent, 0)
        }.getOrNull()
        if (resolvable == null) {
            Log.d("AURA_SEARCH", "voice=unavailable")
            onUnavailable()
        } else {
            runCatching { voiceLauncher.launch(intent) }.onFailure { e ->
                Log.d("AURA_SEARCH", "voice=unavailable (${e::class.java.simpleName})")
                onUnavailable()
            }
        }
    }
}

@Composable
internal fun SearchHeaderAndQueryBar(
    query: String,
    graph: SearchFocusGraph,
    runtime: FocusRuntime,
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onStartVoiceSearch: () -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.search_title), style = MaterialTheme.typography.headlineLarge, color = TextPrimary)
        Spacer(Modifier.weight(1f))
        Button(
            onClick = onBack,
            modifier = Modifier.searchTarget(graph.backId)
        ) { Text(stringResource(R.string.action_back)) }
    }
    Spacer(Modifier.height(16.dp))

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 56.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AuraTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = stringResource(R.string.search_hint),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            onKeyboardAction = { onSubmit() },
            modifier = Modifier
                .weight(1f)
                .searchTarget(graph.fieldId)
                .onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.DirectionDown -> graph.belowSearchField()?.let { target ->
                            runtime.enter(target)
                            true
                        } ?: false
                        Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> {
                            onSubmit()
                            true
                        }
                        else -> false
                    }
                }
        )
        Spacer(Modifier.width(16.dp))
        VoiceSearchButton(
            modifier = Modifier.searchTarget(graph.voiceId),
            onClick = onStartVoiceSearch
        )
    }
}

@Composable
internal fun SearchRecentSection(
    recentTerms: List<String>,
    graph: SearchFocusGraph,
    onRunTerm: (String) -> Unit,
    onRemoveTerm: (String) -> Unit,
    onClearHistory: () -> Unit
) {
    Text(
        stringResource(R.string.search_recent),
        style = MaterialTheme.typography.labelLarge,
        color = TextSecondary,
        modifier = Modifier.padding(horizontal = 56.dp)
    )
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.width(56.dp))
        recentTerms.forEach { term ->
            key(term) {
                RecentQueryChip(
                    text = term,
                    modifier = Modifier.searchTarget(graph.recentId(term)),
                    onRun = { onRunTerm(term) },
                    onRemove = { onRemoveTerm(term) }
                )
            }
        }
        ClearHistoryChip(
            modifier = Modifier.searchTarget(graph.clearHistoryId),
            onClick = onClearHistory
        )
        Spacer(Modifier.width(56.dp))
    }
    Text(
        stringResource(R.string.search_recent_hint),
        fontSize = 12.sp,
        color = TextSecondary,
        modifier = Modifier.padding(horizontal = 56.dp, vertical = 6.dp)
    )
}

/**
 * One recent-search chip. Focus ring + fill follow the app's language
 * (SurfaceHigh fill, amber border). OK re-runs, a held OK removes.
 * .onFocusChanged MUST precede .clickable or the ring never renders.
 */
@Composable
private fun RecentQueryChip(
    text: String,
    modifier: Modifier = Modifier,
    onRun: () -> Unit,
    onRemove: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.pill
    Row(
        modifier = modifier
            .clip(shape)
            .background(if (focused) SurfaceHigh else Border.copy(alpha = 0.35f))
            .then(if (focused) Modifier.border(2.dp, Accent, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .contextMenuKeys(onRemove)
            .clickable { onRun() }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, color = if (focused) TextPrimary else TextSecondary, fontSize = 14.sp)
    }
}

/** Trail of the recent-search row: wipes the history and returns focus to the field. */
@Composable
private fun ClearHistoryChip(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.pill
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (focused) SurfaceHigh else Color.Transparent)
            .then(
                if (focused) Modifier.border(AuraSizes.focusBorder, Accent, shape)
                else Modifier.border(AuraSizes.hairline, Border, shape)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = AuraSpacing.md, vertical = AuraSpacing.xs),
        contentAlignment = Alignment.Center
    ) {
        Text(
            stringResource(R.string.search_clear_history),
            color = if (focused) TextPrimary else TextSecondary,
            fontSize = AuraTypography.bodySmall
        )
    }
}

/** Dismissible coachmark reminding users they can type searches from Aura Remote. */
@Composable
internal fun RemoteSearchTipBanner(
    dismissModifier: Modifier = Modifier,
    onDismiss: () -> Unit
) {
    var dismissFocused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 56.dp, vertical = 8.dp)
            .clip(AuraShapes.control)
            .background(SurfaceHigh.copy(alpha = 0.7f))
            .border(1.dp, Border, AuraShapes.control)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.search_remote_tip),
            color = TextSecondary,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = dismissModifier
                .clip(AuraShapes.pill)
                .background(if (dismissFocused) Accent else SurfaceHigh)
                .border(
                    width = if (dismissFocused) 2.dp else 1.dp,
                    color = if (dismissFocused) TextPrimary else Border,
                    shape = AuraShapes.pill
                )
                .onFocusChanged { dismissFocused = it.isFocused }
                .clickable { onDismiss() }
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text(
                text = stringResource(R.string.search_remote_tip_dismiss),
                color = if (dismissFocused) AuraColors.OnAccent else TextPrimary,
                fontSize = 12.sp
            )
        }
    }
}

/** Mic beside the query field; same focus language as the chips. */
@Composable
internal fun VoiceSearchButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = AuraShapes.pill
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (focused) SurfaceHigh else Border.copy(alpha = 0.35f))
            .then(if (focused) Modifier.border(2.dp, Accent, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            stringResource(R.string.search_voice),
            color = if (focused) TextPrimary else TextSecondary,
            fontSize = 14.sp
        )
    }
}

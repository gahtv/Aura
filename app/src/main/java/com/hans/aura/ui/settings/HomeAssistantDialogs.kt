@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.hans.aura.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.hans.aura.R
import com.hans.aura.data.Prefs
import com.hans.aura.data.ha.HomeAssistantClient
import com.hans.aura.data.ha.HomeAssistantVolumeController
import com.hans.aura.ui.common.AuraTextField
import com.hans.aura.ui.common.Dpad
import com.hans.aura.ui.common.FocusId
import com.hans.aura.ui.common.OverlayFocusScope
import com.hans.aura.ui.common.focusTraceRegion
import com.hans.aura.ui.common.overlayInputTrap
import com.hans.aura.ui.common.rememberOverlayFocus
import com.hans.aura.ui.theme.AuraColors
import com.hans.aura.ui.theme.AuraShapes
import com.hans.aura.ui.theme.AuraSizes
import com.hans.aura.ui.theme.AuraSpacing
import com.hans.aura.ui.theme.AuraTypography
import com.hans.aura.ui.theme.Border
import com.hans.aura.ui.theme.Surface
import com.hans.aura.ui.theme.TextPrimary
import com.hans.aura.ui.theme.TextSecondary
import com.hans.aura.util.AuraLog
import com.hans.aura.util.AuraTag
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Server URL + access token dialog. Save & Test runs the real HA probe
 * first: only a successful test saves the credentials (a TV has no other
 * recovery path for a wrong token), and a failure is surfaced inline.
 *
 * Rendered at the SCREEN ROOT by SettingsScreen, focus-trapped, BACK dismisses.
 * The entity picker lives in HomeAssistantEntityPicker.kt.
 */
@Composable
internal fun HaCredentialsDialog(
    haVolume: HomeAssistantVolumeController,
    origin: FocusId? = null,
    onDismiss: () -> Unit
) = OverlayFocusScope(Unit, origin = origin) {
    BackHandler { onDismiss() }
    val scope = rememberCoroutineScope()
    val focus = rememberOverlayFocus("ha_credentials")
    var serverUrl by remember { mutableStateOf(Prefs.effectiveHaServerUrl()) }
    var token by remember { mutableStateOf(Prefs.effectiveHaAccessToken()) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val saveEnabled = !busy && serverUrl.isNotBlank() && token.isNotBlank()
    val belowToken = if (saveEnabled) "save" else "cancel"
    // Failure copy is resolved up front: the probe result lands inside a
    // coroutine, where stringResource is not callable.
    val savedMessage = stringResource(R.string.ha_credentials_saved)
    val failedTemplate = stringResource(R.string.ha_credentials_failed_detail)
    val failedFallback = stringResource(R.string.ha_credentials_failed)

    focus.Entry("url")

    val saveAndTest: (Boolean) -> Unit = saveAndTest@{ moveFocusToCancel ->
        val url = serverUrl.trim()
        val tok = token.trim()
        if (busy || url.isBlank() || tok.isBlank()) return@saveAndTest
        busy = true
        feedback = null
        if (moveFocusToCancel) {
            // Move focus off Save before disabling it so FocusRuntime keeps an
            // active modal target while testing and after a failed test.
            focus.move("cancel")
        }
        scope.launch {
            haVolume.testConnection(url, tok)
                .onSuccess {
                    // Retarget guard: a saved server change means the remembered
                    // entity belongs to a DIFFERENT Home Assistant installation.
                    // Clear it BEFORE refreshConfig so volume commands can never
                    // land on a same-named media_player elsewhere. Token rotation
                    // on the same server (normalized base unchanged) keeps it.
                    val previousBase =
                        HomeAssistantClient.normalizeBaseUrl(Prefs.effectiveHaServerUrl())
                    val newBase = HomeAssistantClient.normalizeBaseUrl(url)
                    if (previousBase.isNotBlank() && !previousBase.equals(newBase, ignoreCase = true)) {
                        Prefs.haEntityId = ""
                        Prefs.haEntityName = ""
                        AuraLog.i(AuraTag.HA, "server changed: cleared volume target")
                    }
                    Prefs.haServerUrl = url
                    Prefs.haAccessToken = tok
                    haVolume.refreshConfig()
                    // Never log the raw URL: it may carry userinfo or a private
                    // hostname — scheme + host only.
                    AuraLog.i(
                        AuraTag.HA,
                        "credentials saved, test ok url=${redactUrlForLog(newBase)}"
                    )
                    feedback = savedMessage to false
                    delay(900)
                    onDismiss()
                }
                .onFailure { e ->
                    // Exception messages can echo response bodies or the full
                    // request URL: log the class plus a bounded, sanitized
                    // reason only.
                    AuraLog.w(AuraTag.HA, "test connection failed: ${sanitizeLogDetail(e)}")
                    val detail = sanitizeFeedback(e.message)
                    feedback = (detail?.let { failedTemplate.format(it) } ?: failedFallback) to true
                    busy = false
                }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .focusTraceRegion("ha_credentials")
            .background(AuraColors.DialogScrim),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .widthIn(max = AuraSizes.dialogWidth)
                .clip(AuraShapes.dialog)
                .background(Surface)
                .border(AuraSizes.hairline, Border, AuraShapes.dialog)
                // Trap the cursor: without this DOWN escapes to the settings
                // list behind the scrim.
                .overlayInputTrap()
                .padding(AuraSpacing.xl)
        ) {
            Text(
                stringResource(R.string.ha_credentials_title),
                fontSize = AuraTypography.title,
                color = TextPrimary
            )
            Spacer(Modifier.height(AuraSpacing.xs))
            Text(
                stringResource(R.string.ha_credentials_hint),
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Spacer(Modifier.height(AuraSpacing.lg))

            AuraTextField(
                value = serverUrl,
                onValueChange = { serverUrl = it },
                placeholder = stringResource(R.string.ha_credentials_url_placeholder),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                onKeyboardAction = { focus.move("token") },
                modifier = Modifier
                    .fillMaxWidth()
                    .then(focus.target("url", down = "token", delegate = setOf(Dpad.Left, Dpad.Right)))
                    // A material3 TextField consumes direction keys for caret
                    // movement before focus search runs — route DOWN in the
                    // preview pass (same pattern as the playlist dialogs).
                    // Center/Enter are deliberately NOT intercepted: on a TV
                    // remote OK must open the IME keyboard, and the Next IME
                    // action moves on.
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        if (e.key == Key.DirectionDown) {
                            focus.move("token")
                            true
                        } else {
                            false
                        }
                    }
            )
            Spacer(Modifier.height(AuraSpacing.md))
            AuraTextField(
                value = token,
                onValueChange = { token = it },
                placeholder = stringResource(R.string.ha_credentials_token_placeholder),
                secure = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = { saveAndTest(false) },
                modifier = Modifier
                    .fillMaxWidth()
                    .then(focus.target("token", up = "url", down = belowToken, delegate = setOf(Dpad.Left, Dpad.Right)))
                    // UP/DOWN stay intercepted (caret movement would eat them
                    // before focus search). Center/Enter are NOT: OK opens the
                    // IME, and ImeAction.Done runs Save & test.
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.DirectionUp -> {
                                focus.move("url")
                                true
                            }
                            Key.DirectionDown -> {
                                focus.move(belowToken)
                                true
                            }
                            else -> false
                        }
                    }
            )
            feedback?.let { (text, isError) ->
                Spacer(Modifier.height(AuraSpacing.sm))
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isError) AuraColors.ErrorText else TextPrimary
                )
            }
            Spacer(Modifier.height(AuraSpacing.lg))
            Row(horizontalArrangement = Arrangement.spacedBy(AuraSpacing.md)) {
                androidx.tv.material3.Button(
                    onClick = { saveAndTest(true) },
                    enabled = saveEnabled,
                    modifier = focus.target("save", enabled = saveEnabled, up = "token", right = "cancel")
                ) {
                    Text(
                        stringResource(
                            if (busy) R.string.ha_credentials_testing else R.string.ha_credentials_save
                        )
                    )
                }
                androidx.tv.material3.Button(
                    onClick = onDismiss,
                    modifier = focus.target("cancel", up = "token", left = "save".takeIf { saveEnabled })
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }
    }
}

/**
 * A failure message users may read: the probe body can be an HTML error page
 * from a proxy, so markup is stripped, runs of whitespace are collapsed and
 * the snippet is bounded. Null when nothing readable is left.
 */
internal fun sanitizeFeedback(raw: String?): String? = raw
    ?.replace(Regex("<[^>]*>"), " ")
    ?.replace(Regex("\\s+"), " ")
    ?.trim()
    ?.take(160)
    ?.ifBlank { null }

/**
 * Bounded detail for a logcat warning: the exception CLASS plus a sanitized
 * reason (markup stripped, whitespace collapsed, no raw body dumps). Never
 * include [Throwable.message] raw — the client snippets can carry response
 * bodies or the full request URL.
 */
internal fun sanitizeLogDetail(error: Throwable): String =
    "${error.javaClass.simpleName}: ${sanitizeFeedback(error.message) ?: "no detail"}"

/**
 * Scheme + host (+ non-default port) only, for logs. A pasted server URL can
 * carry userinfo (`http://user:pass@host`) or a private path/query that must
 * never reach logcat; `"<invalid-url>"` when it is not a parseable URL.
 */
internal fun redactUrlForLog(raw: String): String {
    val url = raw.trim().toHttpUrlOrNull() ?: return "<invalid-url>"
    val authority = when (url.port) {
        HttpUrl.defaultPort(url.scheme) -> url.host
        else -> "${url.host}:${url.port}"
    }
    return "${url.scheme}://$authority"
}

package com.yue.browser.presentation.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import com.yue.browser.R
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yue.browser.data.engine.ExternalAppPromptRequest
import com.yue.browser.presentation.theme.ShapePill

/**
 * Themed Yue modal asking before a tapped link opens an external app.
 *
 * Same design tokens as JudolPromptDialog (24dp dialog shape, surface
 * container with outlineVariant border, pink primary accents, pill buttons)
 * so light/dark modes and localization behave identically across modals.
 *
 * Privacy: the deep-link URL (which may carry a login token/code) never
 * reaches this composable — [ExternalAppPromptRequest] only carries the
 * resolved app label/package. The title is the app name when known; the
 * URL is never shown in any form.
 *
 * Dismissing (back/outside tap) routes through [onCancel]: declining is a
 * decision here, and the client uses it for its anti-spam cooldown.
 */
@Composable
fun ExternalAppPromptDialog(
    request: ExternalAppPromptRequest,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val dialogShape = MaterialTheme.shapes.large
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current

    val appLabel = request.appLabel?.takeIf { it.isNotBlank() }
    val appIcon = remember(request.packageName) {
        request.packageName?.let { pkg ->
            try {
                context.packageManager.getApplicationIcon(pkg)?.let { drawableToImageBitmap(it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.border(
            width = 1.dp,
            color = colors.outlineVariant,
            shape = dialogShape,
        ),
        shape = dialogShape,
        containerColor = colors.surface,
        tonalElevation = 0.dp,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(ShapePill)
                        .background(colors.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (appIcon != null) {
                        Image(
                            bitmap = appIcon,
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.OpenInNew,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = appLabel ?: stringResource(R.string.external_app_prompt_title),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (appLabel == null) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.external_app_prompt_unknown),
                            fontSize = 13.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        text = {
            Text(
                text = stringResource(R.string.external_app_prompt_body),
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = colors.onSurfaceVariant,
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = ShapePill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                ),
            ) {
                Text(
                    text = stringResource(R.string.external_app_prompt_open),
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(
                    text = stringResource(R.string.external_app_prompt_cancel),
                    color = colors.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
    )
}

private fun drawableToImageBitmap(drawable: Drawable, sizePx: Int = 192) =
    Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).let { bitmap ->
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        bitmap.asImageBitmap()
    }

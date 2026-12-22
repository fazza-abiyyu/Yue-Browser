package com.yue.browser.presentation.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yue.browser.R
import com.yue.browser.data.engine.SitePermissionKind
import com.yue.browser.data.engine.SitePermissionPromptRequest
import com.yue.browser.presentation.theme.ShapePill

/**
 * Themed Yue modal asking before a website gets camera, microphone or
 * location access.
 *
 * Uses a fully custom Compose [Dialog] + [Surface] (not Material3 AlertDialog
 * and not the platform AlertDialog) so the design matches the Yue dialog
 * tokens: 24dp shape, surface container with outlineVariant border, pink
 * primary accents, pill buttons, MaterialTheme colors for light/dark modes.
 * All text is localized via string resources.
 *
 * Allow and Block persist the choice per site (via the callbacks owned by the
 * WebView client); Cancel / back / outside tap denies this request without
 * saving a rule, so the site may ask again next time.
 */
@Composable
fun SitePermissionPromptDialog(
    request: SitePermissionPromptRequest,
    onAllow: () -> Unit,
    onBlock: () -> Unit,
    onCancel: () -> Unit,
) {
    val dialogShape = MaterialTheme.shapes.large
    val colors = MaterialTheme.colorScheme

    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.dp,
                        color = colors.outlineVariant,
                        shape = dialogShape,
                    ),
                shape = dialogShape,
                color = colors.surface,
                tonalElevation = 0.dp,
            ) {
                Column(modifier = Modifier.padding(24.dp)) {
                    // Header: shield badge + title + host
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(ShapePill)
                                .background(colors.primary.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Shield,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.site_permission_prompt_title),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.onSurface,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = request.host,
                                fontSize = 13.sp,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Text(
                        text = stringResource(R.string.site_permission_prompt_body),
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        color = colors.onSurfaceVariant,
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        request.permissions.forEach { kind ->
                            val labelRes = when (kind) {
                                SitePermissionKind.LOCATION -> R.string.permission_location
                                SitePermissionKind.CAMERA -> R.string.permission_camera
                                SitePermissionKind.MICROPHONE -> R.string.permission_microphone
                            }
                            val icon = when (kind) {
                                SitePermissionKind.LOCATION -> Icons.Filled.LocationOn
                                SitePermissionKind.CAMERA -> Icons.Filled.Videocam
                                SitePermissionKind.MICROPHONE -> Icons.Filled.Mic
                            }
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = colors.surfaceVariant,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = colors.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = stringResource(labelRes),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.onSurface,
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = colors.primaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Info,
                                contentDescription = null,
                                tint = colors.onPrimaryContainer,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.site_permission_prompt_remember_note),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = colors.onPrimaryContainer,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onCancel) {
                            Text(
                                text = stringResource(R.string.site_permission_prompt_cancel),
                                color = colors.onSurfaceVariant,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        TextButton(onClick = onBlock) {
                            Text(
                                text = stringResource(R.string.site_permission_prompt_block),
                                color = colors.error,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Button(
                            onClick = onAllow,
                            shape = ShapePill,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.primary,
                                contentColor = colors.onPrimary,
                            ),
                        ) {
                            Text(
                                text = stringResource(R.string.site_permission_prompt_allow),
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}

package com.yue.browser.presentation.ui.components

import com.yue.browser.R
import com.yue.browser.presentation.theme.DarkPill
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.yue.browser.presentation.BrowserViewModel

@Composable
internal fun BoxScope.UndoCloseTabBanner(
    viewModel: BrowserViewModel,
    isDarkMode: Boolean,
    context: android.content.Context
) {
    val lastClosed by viewModel.lastClosedTab.collectAsState()
    if (lastClosed == null) return

    val cardBg = if (isDarkMode) DarkPill else MaterialTheme.colorScheme.surfaceVariant
    val cardText = MaterialTheme.colorScheme.onBackground
    val accentPink = MaterialTheme.colorScheme.primary
    val mutedIcon = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)

    // Posisi mengikuti FAB "+" (end 20dp, bottom 24dp, 56dp): banner ditaruh di kiri FAB
    // pada baseline yang sama, jadi tidak pernah menutupi ikon add tab.
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 88.dp, bottom = 30.dp)
            .zIndex(30f)
    ) {
        Card(
            shape = RoundedCornerShape(22.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            colors = CardDefaults.cardColors(containerColor = cardBg)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Restore,
                    contentDescription = null,
                    tint = accentPink,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    stringResource(R.string.tab_undo_closed),
                    style = MaterialTheme.typography.bodySmall,
                    color = cardText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    stringResource(R.string.tab_undo_action),
                    color = accentPink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable {
                            viewModel.undoCloseTab(context)
                            viewModel.lastClosedTab.value = null
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable { viewModel.lastClosedTab.value = null },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = mutedIcon,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

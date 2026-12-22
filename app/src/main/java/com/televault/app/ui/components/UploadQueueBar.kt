package com.televault.app.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.televault.app.data.media.formatBytes
import com.televault.app.data.tdlib.UploadStatus
import com.televault.app.data.tdlib.UploadTask

@Composable
fun UploadQueueBar(
    tasks: List<UploadTask>,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onClearFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable { mutableStateOf(false) }

    AnimatedVisibility(
        visible = tasks.isNotEmpty(),
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier
    ) {
        val activeCount = tasks.count {
            it.status == UploadStatus.QUEUED || it.status == UploadStatus.PREPARING || it.status == UploadStatus.UPLOADING
        }
        val failedCount = tasks.count { it.status == UploadStatus.FAILED }
        val completedCount = tasks.count { it.status == UploadStatus.COMPLETED }
        val totalBytes = tasks.sumOf { it.fileSize }
        val uploadedBytes = tasks.sumOf {
            when (it.status) {
                UploadStatus.COMPLETED -> it.fileSize
                UploadStatus.UPLOADING -> it.uploadedBytes
                else -> 0L
            }
        }
        val overallProgress = if (totalBytes > 0L) (uploadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

        ElevatedCard(
            shape = RoundedCornerShape(20.dp),
            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 6.dp),
            colors = CardDefaults.elevatedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = when {
                            activeCount > 0 -> Icons.Rounded.CloudUpload
                            failedCount > 0 -> Icons.Rounded.ErrorOutline
                            else -> Icons.Rounded.CheckCircle
                        },
                        contentDescription = null,
                        tint = when {
                            activeCount > 0 -> MaterialTheme.colorScheme.primary
                            failedCount > 0 -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.secondary
                        },
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        val headline = when {
                            activeCount > 0 -> "Uploading $activeCount file${if (activeCount > 1) "s" else ""}…"
                            failedCount > 0 -> "$failedCount upload${if (failedCount > 1) "s" else ""} failed"
                            else -> "Uploaded $completedCount file${if (completedCount > 1) "s" else ""}"
                        }
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val detail = if (activeCount > 0 && totalBytes > 0L) {
                            "${formatBytes(uploadedBytes)} / ${formatBytes(totalBytes)} • ${(overallProgress * 100).toInt()}%"
                        } else if (failedCount > 0) {
                            "Tap to retry or dismiss"
                        } else {
                            "Original quality preserved"
                        }
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (activeCount == 0 && completedCount > 0) {
                        TextButton(onClick = onClearFinished) {
                            Text("Clear")
                        }
                    }

                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                        contentDescription = if (expanded) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (activeCount > 0) {
                    LinearProgressIndicator(
                        progress = { overallProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .padding(horizontal = 14.dp)
                            .clip(RoundedCornerShape(2.dp))
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }

                AnimatedVisibility(visible = expanded) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                        ) {
                            items(tasks, key = { it.id }) { task ->
                                UploadTaskRow(
                                    task = task,
                                    onRetry = { onRetry(task.id) },
                                    onCancel = { onCancel(task.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UploadTaskRow(
    task: UploadTask,
    onRetry: () -> Unit,
    onCancel: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = task.fileName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val statusText = when (task.status) {
                UploadStatus.QUEUED -> "Queued • ${task.targetLabel}"
                UploadStatus.PREPARING -> "Preparing original file…"
                UploadStatus.UPLOADING -> "${formatBytes(task.uploadedBytes)} / ${formatBytes(task.fileSize)} • ${task.targetLabel}"
                UploadStatus.COMPLETED -> "Done • ${formatBytes(task.fileSize)}"
                UploadStatus.FAILED -> task.errorMessage ?: "Upload failed"
                UploadStatus.CANCELLED -> "Cancelled"
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = if (task.status == UploadStatus.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (task.status == UploadStatus.UPLOADING) {
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { task.progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            }
        }

        if (task.status == UploadStatus.FAILED) {
            IconButton(onClick = onRetry, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Retry", modifier = Modifier.size(18.dp))
            }
        }
        if (task.status == UploadStatus.QUEUED || task.status == UploadStatus.PREPARING || task.status == UploadStatus.UPLOADING || task.status == UploadStatus.FAILED) {
            IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = "Cancel", modifier = Modifier.size(18.dp))
            }
        } else {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Completed",
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

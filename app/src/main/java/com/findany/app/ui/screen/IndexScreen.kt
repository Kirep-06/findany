package com.findany.app.ui.screen

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.findany.app.R
import com.findany.app.data.indexer.IndexState

@Composable
internal fun IndexScreen(state: IndexState, onRetry: () -> Unit) {
    SetupLayout {
        when (state) {
            IndexState.Preparing -> {
                Text(stringResource(R.string.index_preparing), style = MaterialTheme.typography.titleLarge)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            is IndexState.Scanning -> {
                Text(stringResource(R.string.index_scanning), style = MaterialTheme.typography.titleLarge)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                FileCount(state.fileCount)
            }
            is IndexState.Ready -> {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Text(
                        stringResource(R.string.index_ready),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                FileCount(state.fileCount)
                if (state.skipped > 0) {
                    Text(
                        pluralStringResource(R.plurals.index_skipped, state.skipped.toInt(), state.skipped),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IndexState.Failed -> {
                Text(stringResource(R.string.index_failed), style = MaterialTheme.typography.titleLarge)
                Button(onClick = onRetry) {
                    Text(stringResource(R.string.index_retry))
                }
            }
        }
    }
}

@Composable
private fun FileCount(count: Long) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            pluralStringResource(R.plurals.index_file_count, count.toInt(), count),
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

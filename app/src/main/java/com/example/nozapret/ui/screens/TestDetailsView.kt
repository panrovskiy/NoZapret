package com.example.nozapret.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.nozapret.MainViewModel
import com.example.nozapret.R
import com.example.nozapret.ui.getLocalizedStrategyName

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TestDetailsView(
    strategyName: String, 
    results: Map<String, MainViewModel.TlsTestResult>,
    onBack: () -> Unit,
    onApply: (String) -> Unit,
    onUseAsCustom: (String) -> Unit,
    onShowInfo: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().heightIn(max = 600.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { onShowInfo(strategyName) },
                    modifier = Modifier.size(32.dp).padding(end = 8.dp)
                ) {
                    Icon(
                        Icons.Rounded.Info,
                        null, 
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Text(
                    getLocalizedStrategyName(strategyName), 
                    style = MaterialTheme.typography.headlineSmall, 
                    fontWeight = FontWeight.ExtraBold
                )
            }
            IconButton(
                onClick = onBack,
                colors = IconButtonDefaults.iconButtonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) { Icon(Icons.Rounded.Close, null) }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { onApply(strategyName) },
                modifier = Modifier.weight(1f),
                shape = MaterialTheme.shapes.medium
            ) {
                Text(stringResource(R.string.btn_apply_and_run))
            }
            OutlinedButton(
                onClick = { onUseAsCustom(strategyName) },
                modifier = Modifier.weight(1f),
                shape = MaterialTheme.shapes.medium
            ) {
                Text(stringResource(R.string.btn_use_in_custom))
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        val dnsResults = results.values.firstOrNull { it.dnsResults.isNotEmpty() }?.dnsResults ?: emptyList()
        val sortedSites = results.keys.sortedWith(compareByDescending<String> { results[it]?.success == true }.thenBy { it })
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (dnsResults.isNotEmpty()) {
                item {
                    Text(
                        stringResource(R.string.title_dns_diagnostics),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        dnsResults.forEach { dns ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (dns.success)
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f)
                                    else
                                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.15f)
                                ),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        dns.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        val statusText = if (dns.success) "OK (${dns.pingMs} ms)" else "FAIL"
                                        val statusColor = if (dns.success) Color(0xFF4CAF50) else MaterialTheme.colorScheme.error
                                        Text(
                                            statusText,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = statusColor
                                        )
                                        Icon(
                                            if (dns.success) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel,
                                            null,
                                            tint = statusColor,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }

            items(sortedSites) { site ->
                val result = results[site] ?: MainViewModel.TlsTestResult(false)
                val success = result.success
                val ping = result.ping
                
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (success)
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f)
                        else
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.2f)
                    ),
                    shape = MaterialTheme.shapes.large,
                    border = BorderStroke(
                        1.dp, 
                        if (success) MaterialTheme.colorScheme.primary.copy(alpha = 0.1f) 
                        else MaterialTheme.colorScheme.error.copy(alpha = 0.1f)
                    )
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                site, 
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (success && ping != null && ping > 0) {
                                    val pingColor = when {
                                        ping < 200 -> Color(0xFF4CAF50)
                                        ping < 500 -> Color(0xFFFFC107)
                                        else -> Color(0xFFF44336)
                                    }
                                    Text(
                                        "${ping}ms",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = pingColor
                                    )
                                } else if (!success) {
                                    Text(
                                        "Failed",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                
                                Icon(
                                    if (success) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel,
                                    null,
                                    tint = if (success) Color(0xFF4CAF50) else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                        Spacer(modifier = Modifier.height(10.dp))

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CheckRow("HTTP", result.httpCheck)
                            CheckRow("TLS 1.2", result.tls12Check)
                            CheckRow("TLS 1.3", result.tls13Check)
                        }
                    }
                }
            }
            if (sortedSites.isEmpty()) {
                item {
                    Box(modifier = Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.no_results_yet), 
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(32.dp))
    }
}

@Composable
private fun CheckRow(label: String, detail: MainViewModel.CheckDetail) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            when (detail.state) {
                MainViewModel.CheckState.PASSED -> {
                    Text(
                        if (detail.durationMs != null) "${detail.durationMs}ms" else "PASSED",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF4CAF50)
                    )
                    Icon(
                        Icons.Rounded.CheckCircle,
                        null,
                        tint = Color(0xFF4CAF50),
                        modifier = Modifier.size(16.dp)
                    )
                }
                MainViewModel.CheckState.FAILED -> {
                    Text(
                        detail.error ?: "FAILED",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        Icons.Rounded.Cancel,
                        null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                }
                MainViewModel.CheckState.UNSUPPORTED -> {
                    Text(
                        "UNSUPPORTED",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Icon(
                        Icons.Rounded.RemoveCircleOutline,
                        null,
                        tint = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(16.dp)
                    )
                }
                MainViewModel.CheckState.RUNNING -> {
                    Text(
                        "Testing...",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                MainViewModel.CheckState.NOT_STARTED, MainViewModel.CheckState.CANCELLED -> {
                    Text(
                        "-",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                    )
                }
            }
        }
    }
}

package com.jirofetch.app.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jirofetch.app.engine.srt.SrtConverterEngine
import com.jirofetch.app.ui.MainUiState
import com.jirofetch.app.ui.theme.FetchColors

@Composable
fun SrtLabScreen(
    ui: MainUiState,
    onRawInputChange: (String) -> Unit,
    onTitleChange: (String) -> Unit,
    onToggleStripSoundTags: (Boolean) -> Unit,
    onToggleSmartMerge: (Boolean) -> Unit,
    onLoadFileUri: (Uri) -> Unit,
    onCopySrt: () -> Unit,
    onSaveSrt: () -> Unit,
    onShareSrt: () -> Unit
) {
    val context = LocalContext.current
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onLoadFileUri(uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = FetchColors.Surface),
                border = BorderStroke(1.dp, FetchColors.Hairline),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Clean .SRT Converter",
                            style = MaterialTheme.typography.titleMedium,
                            color = FetchColors.TextPrimary
                        )
                        Surface(
                            color = FetchColors.SurfaceInset,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                "${ui.srtResult.detectedFormat.name} · ${ui.srtResult.cues.size} cues",
                                style = MaterialTheme.typography.labelSmall,
                                color = FetchColors.ElectricBlue,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = ui.srtTitle,
                        onValueChange = onTitleChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Output filename (.srt)") }
                    )

                    OutlinedTextField(
                        value = ui.srtRawInput,
                        onValueChange = onRawInputChange,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 200.dp),
                        placeholder = {
                            Text("Paste YouTube Transcript ([00:00:02] ...), WebVTT, JSON3, XML, or raw .SRT")
                        }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                if (clip.isNotBlank()) onRawInputChange(clip)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Paste")
                        }
                        OutlinedButton(
                            onClick = { filePicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import File")
                        }
                        IconButton(onClick = { onRawInputChange("") }) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = ui.stripSoundTags,
                            onClick = { onToggleStripSoundTags(!ui.stripSoundTags) },
                            label = { Text("Strip [Music] tags") }
                        )
                        FilterChip(
                            selected = ui.smartMergeFragments,
                            onClick = { onToggleSmartMerge(!ui.smartMergeFragments) },
                            label = { Text("Smart Merge") }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onCopySrt,
                            enabled = ui.srtResult.cues.isNotEmpty(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy")
                        }
                        Button(
                            onClick = onSaveSrt,
                            enabled = ui.srtResult.cues.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = FetchColors.Cobalt)
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Save .SRT")
                        }
                        Button(
                            onClick = onShareSrt,
                            enabled = ui.srtResult.cues.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = FetchColors.Amber, contentColor = FetchColors.Canvas)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("JiroCap", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        if (ui.srtResult.cues.isNotEmpty()) {
            item {
                val capNote = if (ui.srtResult.cues.size > 250) {
                    "Previewing first 250 of ${ui.srtResult.cues.size} cues (Save exports all)"
                } else {
                    "Clean .SRT Preview (${ui.srtResult.cues.size} cues)"
                }
                Text(
                    capNote,
                    style = MaterialTheme.typography.titleSmall,
                    color = FetchColors.ElectricBlue
                )
            }
            items(ui.srtResult.cues.take(250), key = { "${it.index}_${it.startMs}" }) { cue ->
                Surface(
                    color = FetchColors.Surface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, FetchColors.Hairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            "#${cue.index}  ${SrtConverterEngine.formatSrtTimestamp(cue.startMs)} --> ${SrtConverterEngine.formatSrtTimestamp(cue.endMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = FetchColors.ElectricBlue
                        )
                        Text(
                            cue.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = FetchColors.TextPrimary
                        )
                    }
                }
            }
        }
    }
}

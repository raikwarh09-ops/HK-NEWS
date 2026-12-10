package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PictureInPicture
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.NewsProject
import com.example.ui.theme.NewsAmber
import com.example.ui.theme.NewsGold
import com.example.ui.theme.NewsRedPrimary

/**
 * Multi-Layer Studio Control Card:
 * Enables 1-tap Add & Delete for:
 * 1. Main Video / Photo
 * 2. Video-in-Video (PIP / Split Screen Layer)
 * 3. Photo-on-Video (Draggable Photo Overlay Layer)
 * 4. Voice Audio Layer (Mic Record + Audio File Picker)
 */
@Composable
fun StudioLayerManagerCard(
    project: NewsProject,
    hasPrimaryMedia: Boolean,
    isVoiceRecording: Boolean,
    onAddPrimaryMedia: () -> Unit,
    onDeletePrimaryMedia: () -> Unit,
    onAddSecondaryVideo: () -> Unit,
    onDeleteSecondaryVideo: () -> Unit,
    onUpdateLayoutMode: (String) -> Unit,
    onUpdateSecondaryVolume: (Float) -> Unit,
    onAddPhotoOverlay: () -> Unit,
    onDeletePhotoOverlay: () -> Unit,
    onUpdatePhotoOverlayStyle: (scale: Float?, opacity: Float?) -> Unit,
    onToggleVoiceRecord: () -> Unit,
    onPickVoiceAudioFile: () -> Unit,
    onDeleteVoiceLayer: () -> Unit,
    onUpdateVoiceVolume: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val hasPipVideo = !project.secondaryMediaUri.isNullOrBlank()
    val hasPhotoOverlay = !project.photoOverlayUri.isNullOrBlank()
    val hasVoiceLayer = !project.voiceLayerUri.isNullOrBlank()

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("studio_layer_manager_card"),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF131D31)),
        border = androidx.compose.foundation.BorderStroke(1.dp, NewsGold.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Default.Layers, contentDescription = null, tint = NewsGold, modifier = Modifier.size(18.dp))
                    Text(
                        text = "मल्टी-लेयर वीडियो / फ़ोटो / वॉइस स्टूडियो",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            // 1. Primary Video / Photo Layer
            LayerActionRow(
                title = "1. मुख्य वीडियो / फ़ोटो बैकग्राउंड",
                status = if (hasPrimaryMedia) "सक्रिय (गैलरी मीडिया)" else "वर्चुअल न्यूज़ स्टूडियो",
                isActive = hasPrimaryMedia,
                addLabel = if (hasPrimaryMedia) "बदलें" else "जोड़ें",
                addIcon = Icons.Default.VideoLibrary,
                addTag = "btn_add_primary_layer",
                deleteTag = "btn_delete_primary_layer",
                onAdd = onAddPrimaryMedia,
                onDelete = onDeletePrimaryMedia
            )

            // 2. Video-in-Video (PIP / Split Screen) Layer
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0A101E))
                    .border(0.75.dp, if (hasPipVideo) NewsGold.copy(alpha = 0.7f) else Color(0x22FFFFFF), RoundedCornerShape(8.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LayerActionRow(
                    title = "2. वीडियो में वीडियो (PIP / Split लेयर)",
                    status = if (hasPipVideo) "वीडियो/फ़ोटो लेयर जुड़ी है (${project.layoutMode})" else "कोई PIP लेयर नहीं",
                    isActive = hasPipVideo,
                    addLabel = if (hasPipVideo) "बदलें" else "वीडियो जोड़ें",
                    addIcon = Icons.Default.PictureInPicture,
                    addTag = "btn_add_pip_video_layer",
                    deleteTag = "btn_delete_pip_video_layer",
                    onAdd = onAddSecondaryVideo,
                    onDelete = onDeleteSecondaryVideo
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("FULLSCREEN" to "फुल", "PIP_CORNER" to "PIP कोना", "SPLIT_SCREEN" to "50:50 स्प्लिट").forEach { (mode, lbl) ->
                        val sel = project.layoutMode == mode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(34.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (sel) NewsRedPrimary else Color(0xFF1E293B))
                                .clickable { onUpdateLayoutMode(mode) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(lbl, color = if (sel) Color.White else NewsAmber, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (hasPipVideo) {
                    Text(
                        text = "PIP वीडियो वॉल्यूम: ${(project.secondaryMediaVolume * 100).toInt()}%",
                        color = Color.LightGray,
                        fontSize = 10.sp
                    )
                    Slider(
                        value = project.secondaryMediaVolume,
                        onValueChange = onUpdateSecondaryVolume,
                        valueRange = 0f..1f,
                        colors = SliderDefaults.colors(thumbColor = NewsGold, activeTrackColor = NewsRedPrimary),
                        modifier = Modifier.fillMaxWidth().height(26.dp)
                    )
                }
            }

            // 3. Independent Photo-on-Video Layer
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0A101E))
                    .border(0.75.dp, if (hasPhotoOverlay) NewsGold.copy(alpha = 0.7f) else Color(0x22FFFFFF), RoundedCornerShape(8.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LayerActionRow(
                    title = "3. वीडियो पर फ़ोटो लेयर (Draggable Photo)",
                    status = if (hasPhotoOverlay) "फ़ोटो लेयर जुड़ी है • उंगली से खिसकाएँ" else "कोई फ़ोटो लेयर नहीं",
                    isActive = hasPhotoOverlay,
                    addLabel = if (hasPhotoOverlay) "बदलें" else "फ़ोटो जोड़ें",
                    addIcon = Icons.Default.AddPhotoAlternate,
                    addTag = "btn_add_photo_overlay_layer",
                    deleteTag = "btn_delete_photo_overlay_layer",
                    onAdd = onAddPhotoOverlay,
                    onDelete = onDeletePhotoOverlay
                )
                if (hasPhotoOverlay) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "आकार: ${(project.photoOverlayScale * 100).toInt()}%",
                                color = NewsAmber,
                                fontSize = 10.sp
                            )
                            Slider(
                                value = project.photoOverlayScale,
                                onValueChange = { onUpdatePhotoOverlayStyle(it, null) },
                                valueRange = 0.4f..2.2f,
                                colors = SliderDefaults.colors(thumbColor = NewsGold, activeTrackColor = NewsRedPrimary),
                                modifier = Modifier.fillMaxWidth().height(26.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "पारदर्शिता: ${(project.photoOverlayOpacity * 100).toInt()}%",
                                color = NewsAmber,
                                fontSize = 10.sp
                            )
                            Slider(
                                value = project.photoOverlayOpacity,
                                onValueChange = { onUpdatePhotoOverlayStyle(null, it) },
                                valueRange = 0.2f..1.0f,
                                colors = SliderDefaults.colors(thumbColor = NewsGold, activeTrackColor = NewsRedPrimary),
                                modifier = Modifier.fillMaxWidth().height(26.dp)
                            )
                        }
                    }
                }
            }

            // 4. Voice Audio Layer (Mic + Audio File)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0A101E))
                    .border(0.75.dp, if (hasVoiceLayer || isVoiceRecording) NewsGold.copy(alpha = 0.7f) else Color(0x22FFFFFF), RoundedCornerShape(8.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "4. वॉइस / ऑडियो लेयर (Voiceover)",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                        Text(
                            text = when {
                                isVoiceRecording -> "🔴 रिकॉर्डिंग चालू है... बोलें!"
                                hasVoiceLayer -> "✅ वॉइस लेयर सक्रिय • एक्सपोर्ट में मिक्स होगी"
                                else -> "माइक से रिकॉर्ड करें या ऑडियो फ़ाइल जोड़ें"
                            },
                            color = if (hasVoiceLayer || isVoiceRecording) Color(0xFF80CBC4) else Color.Gray,
                            fontSize = 10.sp
                        )
                    }
                    if (hasVoiceLayer) {
                        IconButton(
                            onClick = onDeleteVoiceLayer,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("btn_delete_voice_layer")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "वॉइस लेयर हटाएँ",
                                tint = Color(0xFFFF5252)
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onToggleVoiceRecord,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("btn_record_voice_layer"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isVoiceRecording) Color(0xFFD50000) else Color(0xFF6A1B9A)
                        ),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(
                            imageVector = if (isVoiceRecording) Icons.Default.Stop else Icons.Default.Mic,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (isVoiceRecording) "रोकें व जोड़ें" else "माइक रिकॉर्ड",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    OutlinedButton(
                        onClick = onPickVoiceAudioFile,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("btn_pick_voice_audio_layer"),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = NewsGold, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("ऑडियो चुनें", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                if (hasVoiceLayer) {
                    Text(
                        text = "वॉइस लेयर वॉल्यूम: ${(project.voiceLayerVolume * 100).toInt()}%",
                        color = NewsAmber,
                        fontSize = 10.sp
                    )
                    Slider(
                        value = project.voiceLayerVolume,
                        onValueChange = onUpdateVoiceVolume,
                        valueRange = 0f..1.5f,
                        colors = SliderDefaults.colors(thumbColor = NewsGold, activeTrackColor = Color(0xFFAB47BC)),
                        modifier = Modifier.fillMaxWidth().height(26.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LayerActionRow(
    title: String,
    status: String,
    isActive: Boolean,
    addLabel: String,
    addIcon: androidx.compose.ui.graphics.vector.ImageVector,
    addTag: String,
    deleteTag: String,
    onAdd: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
            Text(text = title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            Text(
                text = status,
                color = if (isActive) Color(0xFF80CBC4) else Color.Gray,
                fontSize = 10.sp
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Button(
                onClick = onAdd,
                modifier = Modifier
                    .height(48.dp)
                    .testTag(addTag),
                colors = ButtonDefaults.buttonColors(containerColor = NewsRedPrimary),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp)
            ) {
                Icon(addIcon, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(addLabel, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            if (isActive) {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag(deleteTag)
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "$title हटाएँ",
                        tint = Color(0xFFFF5252)
                    )
                }
            }
        }
    }
}

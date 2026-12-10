package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.ui.theme.NewsGold
import com.example.ui.theme.NewsRedPrimary

/**
 * Multi-Layer Studio Flyout Menu with Add & Delete options for:
 * 1. वीडियो में वीडियो (PIP Video)
 * 2. वीडियो में फ़ोटो (Draggable Photo Layer)
 * 3. वॉइस लेयर (Voice Audio Layer)
 * 4. इफ़ेक्ट (Effect FX)
 * 5. स्टिकर (Sticker Overlays)
 * 6. टेक्स्ट (Headline & Ticker)
 * 7. हैंडराइटिंग (Handwriting Drawing)
 */
@Composable
fun KinemasterLayerMenu(
    isOpen: Boolean,
    hasSecondaryVideo: Boolean = false,
    hasPhotoOverlay: Boolean = false,
    hasVoiceLayer: Boolean = false,
    hasHandwriting: Boolean = false,
    onDismiss: () -> Unit,
    onSelectMedia: () -> Unit,
    onDeleteSecondaryVideo: () -> Unit = {},
    onSelectPhotoLayer: () -> Unit = {},
    onDeletePhotoLayer: () -> Unit = {},
    onSelectVoiceLayer: () -> Unit = {},
    onDeleteVoiceLayer: () -> Unit = {},
    onSelectEffect: () -> Unit,
    onSelectSticker: () -> Unit,
    onSelectText: () -> Unit,
    onSelectHandwriting: () -> Unit,
    onDeleteHandwriting: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (!isOpen) return

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = modifier
                .fillMaxWidth(0.94f)
                .shadow(16.dp, RoundedCornerShape(20.dp))
                .testTag("kinemaster_layer_dialog"),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xF20F172A)),
            border = androidx.compose.foundation.BorderStroke(1.5.dp, NewsGold.copy(alpha = 0.8f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .background(NewsRedPrimary, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Layers,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "लेयर मेनू (Add & Delete)",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp
                            )
                            Text(
                                text = "वीडियो, फ़ोटो, वॉइस व अन्य लेयर्स जोड़ें या हटाएँ",
                                color = Color.LightGray,
                                fontSize = 10.sp
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "बंद करें",
                            tint = Color.Gray,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LayerOptionItem(
                        icon = Icons.Default.Movie,
                        iconBg = Brush.radialGradient(listOf(Color(0xFFE53935), Color(0xFFB71C1C))),
                        titleHindi = "वीडियो में वीडियो (PIP / Split)",
                        subtitle = if (hasSecondaryVideo) "✅ सक्रिय • बदलने या हटाने के लिए टैप करें" else "गैलरी से दूसरी वीडियो जोड़ें",
                        canDelete = hasSecondaryVideo,
                        onDelete = onDeleteSecondaryVideo,
                        onClick = {
                            onDismiss()
                            onSelectMedia()
                        }
                    )

                    LayerOptionItem(
                        icon = Icons.Default.AddPhotoAlternate,
                        iconBg = Brush.radialGradient(listOf(Color(0xFF1E88E5), Color(0xFF0D47A1))),
                        titleHindi = "वीडियो में फ़ोटो (Photo Layer)",
                        subtitle = if (hasPhotoOverlay) "✅ सक्रिय • स्क्रीन पर खिसकाएँ या हटाएँ" else "वीडियो के ऊपर अलग से फ़ोटो जोड़ें",
                        canDelete = hasPhotoOverlay,
                        onDelete = onDeletePhotoLayer,
                        onClick = {
                            onDismiss()
                            onSelectPhotoLayer()
                        }
                    )

                    LayerOptionItem(
                        icon = Icons.Default.Mic,
                        iconBg = Brush.radialGradient(listOf(Color(0xFF43A047), Color(0xFF1B5E20))),
                        titleHindi = "वॉइस लेयर (Voice / Audio)",
                        subtitle = if (hasVoiceLayer) "✅ वॉइस लेयर सक्रिय" else "ऑडियो फ़ाइल या माइक वॉइस जोड़ें",
                        canDelete = hasVoiceLayer,
                        onDelete = onDeleteVoiceLayer,
                        onClick = {
                            onDismiss()
                            onSelectVoiceLayer()
                        }
                    )

                    LayerOptionItem(
                        icon = Icons.Default.AutoAwesome,
                        iconBg = Brush.radialGradient(listOf(Color(0xFF8E24AA), Color(0xFF4A148C))),
                        titleHindi = "इफ़ेक्ट (Effect / FX)",
                        subtitle = "ग्लिच, ब्लर, स्कैनलाइन, एनिमेशन फ़िल्टर",
                        onClick = {
                            onDismiss()
                            onSelectEffect()
                        }
                    )

                    LayerOptionItem(
                        icon = Icons.Default.EmojiEmotions,
                        iconBg = Brush.radialGradient(listOf(Color(0xFF00ACC1), Color(0xFF006064))),
                        titleHindi = "स्टिकर (Stickers / ओवरले)",
                        subtitle = "लाइव स्टैम्प, ब्रेकिंग न्यूज़ टैग, लोगो ऑन/ऑफ़",
                        onClick = {
                            onDismiss()
                            onSelectSticker()
                        }
                    )

                    LayerOptionItem(
                        icon = Icons.Default.TextFields,
                        iconBg = Brush.radialGradient(listOf(Color(0xFFFFB300), Color(0xFFFF6F00))),
                        titleHindi = "टेक्स्ट (Text / हेडलाइन)",
                        subtitle = "न्यूज़ हेडलाइन, टिकर, रिपोर्टर का नाम",
                        onClick = {
                            onDismiss()
                            onSelectText()
                        }
                    )

                    LayerOptionItem(
                        icon = Icons.Default.Create,
                        iconBg = Brush.radialGradient(listOf(Color(0xFFD81B60), Color(0xFF880E4F))),
                        titleHindi = "हैंडराइटिंग (Handwriting / पेन)",
                        subtitle = "स्क्रीन पर उंगली से तीर बनाएं या ड्रॉ करें",
                        canDelete = hasHandwriting,
                        onDelete = onDeleteHandwriting,
                        onClick = {
                            onDismiss()
                            onSelectHandwriting()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun LayerOptionItem(
    icon: ImageVector,
    iconBg: Brush,
    titleHindi: String,
    subtitle: String,
    canDelete: Boolean = false,
    onDelete: () -> Unit = {},
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .shadow(4.dp, CircleShape)
                .clip(CircleShape)
                .background(iconBg)
                .border(1.dp, Color.White.copy(alpha = 0.7f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = titleHindi,
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = titleHindi,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
            Text(
                text = subtitle,
                color = Color.LightGray,
                fontSize = 10.sp
            )
        }

        Text(
            text = if (canDelete) "बदलें" else "जोड़ें ➕",
            color = NewsGold,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )

        if (canDelete) {
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "$titleHindi हटाएँ",
                    tint = Color(0xFFFF5252),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

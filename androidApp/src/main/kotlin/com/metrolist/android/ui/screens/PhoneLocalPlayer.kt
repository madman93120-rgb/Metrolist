package com.metrolist.android.ui.screens

import android.app.Activity
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrolist.android.library.ImadLocalLibrary
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.state.SongMetadataState
import com.metrolist.android.ui.theme.SystemBarAppearance
import com.metrolist.shared.ui.icons.MetrolistIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LocalTheme(val name: String, val top: Color, val bottom: Color, val panel: Color, val accent: Color, val onAccent: Color)
private val themes = listOf(
    LocalTheme("Noir AMOLED", Color(0xFF000000), Color(0xFF000000), Color(0xFF1D1D22), Color(0xFFF0F0F5), Color(0xFF121212)),
    LocalTheme("Bleu nuit", Color(0xFF162749), Color(0xFF080C18), Color(0xFF203457), Color(0xFF8FBAFF), Color(0xFF10213D)),
    LocalTheme("Rouge bordeaux", Color(0xFF511E31), Color(0xFF160A12), Color(0xFF652A40), Color(0xFFFFA9B6), Color(0xFF3F1324)),
    LocalTheme("Vert émeraude", Color(0xFF0D3C34), Color(0xFF061712), Color(0xFF194C41), Color(0xFF7DE4B4), Color(0xFF082B20)),
    LocalTheme("Violet néon", Color(0xFF392367), Color(0xFF0E071E), Color(0xFF482E78), Color(0xFFD8B4FF), Color(0xFF25113E)),
)
private fun timeText(ms: Long): String {
    val n = ms.coerceAtLeast(0) / 1000
    return "${n / 60}:" + (n % 60).toString().padStart(2, '0')
}
private suspend fun artwork(context: Context, id: String): ImageBitmap? = withContext(Dispatchers.IO) {
    val uri = ImadLocalLibrary.localUri(id) ?: return@withContext null
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val data = retriever.embeddedPicture ?: return@withContext null
        if (data.size > 16 * 1024 * 1024) return@withContext null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
        BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    } catch (_: Exception) { null } finally { runCatching { retriever.release() } }
}

@Composable
fun PhoneLocalPlayer(song: SongItem, player: PlayerConnection, database: MusicDatabase, expanded: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shownSong = SongMetadataState.displayed(song)
    var renameOpen by remember(song.id) { mutableStateOf(false) }
    var draftTitle by remember(song.id) { mutableStateOf("") }
    var savingTitle by remember(song.id) { mutableStateOf(false) }
    fun rename(value: String?) {
        val target = song.id
        savingTitle = true
        scope.launch {
            try {
                val updated = ImadLocalLibrary.renameTitle(database, target, value)
                SongMetadataState.publish(database, updated, song)
                renameOpen = false
                Toast.makeText(context, "Titre enregistré", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(context, "Impossible de renommer le titre", Toast.LENGTH_SHORT).show()
            } finally { savingTitle = false }
        }
    }
    DisposableEffect(expanded) {
        if (expanded) SystemBarAppearance.localPlayerDarkBars = true
        onDispose { if (expanded) SystemBarAppearance.localPlayerDarkBars = false }
    }
    val prefs = remember(context) { context.getSharedPreferences("imad_local_player_theme", Context.MODE_PRIVATE) }
    var selected by remember { mutableIntStateOf(prefs.getInt("theme", 0).coerceIn(0, themes.lastIndex)) }
    val theme = themes[selected]
    var chooseTheme by remember { mutableStateOf(false) }
    var pendingTrash by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmTrash by remember(song.id) { mutableStateOf(false) }
    val playing by player.isPlaying.collectAsState()
    val position by player.currentPosition.collectAsState()
    var spin by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing, expanded) {
        if (playing && expanded) {
            var previous = 0L
            while (true) {
                withFrameNanos { now ->
                    if (previous != 0L) spin = (spin + (now - previous) / 1_000_000_000f * 24f) % 360f
                    previous = now
                }
            }
        }
    }
    val duration by player.duration.collectAsState()
    val shuffled by player.shuffleModeEnabled.collectAsState()
    val repeat by player.repeatMode.collectAsState()
    val queue by player.queueSongs.collectAsState()
    val art by produceState<ImageBitmap?>(null, song.id) {
        value = null
        value = artwork(context, song.id)
    }
    var dragging by remember(song.id) { mutableStateOf<Float?>(null) }
    val total = duration.coerceAtLeast(1)
    val ratio = dragging ?: (position.toFloat() / total).coerceIn(0f, 1f)
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val id = pendingTrash
        pendingTrash = null
        if (result.resultCode == Activity.RESULT_OK && id != null) {
            scope.launch {
                database.dao().inLibrary(id, null)
                val snapshot = player.queueSnapshot.value
                val indices = snapshot.displayedItems.mapIndexedNotNull { i, item -> i.takeIf { item.id == id } }.toSet()
                if (indices.isNotEmpty()) player.removeQueueItems(indices, snapshot)
                if (player.currentSong.value?.id == id) {
                    if (snapshot.displayedItems.any { it.id != id }) player.skipToNext() else player.stop()
                }
                Toast.makeText(context, "Morceau placé dans la corbeille", Toast.LENGTH_SHORT).show()
            }
        }
    }
    MaterialTheme(colorScheme = darkColorScheme(primary = theme.accent, onPrimary = theme.onAccent,
        background = theme.bottom, onBackground = Color.White, surface = theme.panel, onSurface = Color.White,
        surfaceVariant = theme.panel, onSurfaceVariant = Color(0xFFC9CBD4), error = Color(0xFFFF777F))) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(theme.top, theme.bottom)))) {
            val artworkSize = (maxHeight - 365.dp).coerceIn(100.dp, 210.dp)
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) {
                        Icon(MetrolistIcons.Outlined.KeyboardArrowDown, "Réduire le lecteur", tint = Color.White)
                    }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("LECTURE LOCALE", color = theme.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Text("Musique du téléphone", color = Color.White, fontSize = 14.sp, maxLines = 1)
                    }
                    TextButton(onClick = { chooseTheme = true }) { Text("Thèmes") }
                    IconButton(onClick = { confirmTrash = true }, enabled = pendingTrash == null,
                        modifier = Modifier.semantics { contentDescription = "Supprimer le morceau" }) {
                        Text("×", color = Color(0xFFFF777F), fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Box(Modifier.widthIn(max = artworkSize).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(28.dp))
                    .background(theme.panel).border(1.dp, theme.accent.copy(alpha = .22f), RoundedCornerShape(28.dp)),
                    contentAlignment = Alignment.Center) {
                    val cover = art
                    if (cover != null) Image(cover, "Pochette du morceau", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else {
                        Canvas(Modifier.fillMaxSize().padding(24.dp)) {
                            val radius = size.minDimension / 2f
                            drawCircle(theme.bottom, radius = radius)
                            for (ring in 1..13) drawCircle(theme.accent.copy(alpha = if (ring % 4 == 0) .26f else .10f), radius = radius * (.32f + ring * .047f), style = Stroke(width = 1.4.dp.toPx()))
                            drawCircle(theme.accent.copy(alpha = .8f), radius = radius * .27f)
                            rotate(spin) {
                                drawLine(theme.accent.copy(alpha = .7f), start = center + Offset(0f, -radius * .82f), end = center + Offset(0f, -radius * .94f), strokeWidth = 3.dp.toPx())
                            }
                        }
                        Text("♫", color = theme.onAccent, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(shownSong.title, color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).clickable { draftTitle = shownSong.title; renameOpen = true })
                    IconButton(onClick = { draftTitle = shownSong.title; renameOpen = true },
                        modifier = Modifier.semantics { contentDescription = "Renommer le titre" }) {
                        Icon(MetrolistIcons.Outlined.Edit, "Renommer le titre", tint = theme.accent)
                    }
                }
                Text(shownSong.artists.joinToString { it.name }.ifBlank { "Audio local" }, color = Color(0xFFC9CBD4), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(top = 5.dp))
                Spacer(Modifier.height(10.dp))
                Slider(value = ratio, enabled = duration > 0, onValueChange = { dragging = it }, onValueChangeFinished = {
                    dragging?.let { player.seekTo((it * total).toLong()) }
                    dragging = null
                }, modifier = Modifier.fillMaxWidth(), colors = SliderDefaults.colors(thumbColor = theme.accent, activeTrackColor = theme.accent, inactiveTrackColor = theme.panel))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(timeText((ratio * total).toLong()), color = Color(0xFFC9CBD4), fontSize = 12.sp)
                    Text(timeText(duration), color = Color(0xFFC9CBD4), fontSize = 12.sp)
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    LocalRoundControl("⏮", "Précédent", theme.panel, Color.White, 56, player::skipToPrevious)
                    LocalRoundControl(if (playing) "Ⅱ" else "▶", if (playing) "Pause" else "Lecture", theme.accent, theme.onAccent, 72, player::togglePlayPause)
                    LocalRoundControl("⏭", "Suivant", theme.panel, Color.White, 56, player::skipToNext)
                }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = player::toggleShuffle) { Text(if (shuffled) "Aléatoire ✓" else "Aléatoire", color = if (shuffled) theme.accent else Color(0xFFC9CBD4)) }
                    TextButton(onClick = player::cycleRepeatMode) { Text(when (repeat) { 1 -> "Répéter 1"; 2 -> "Répéter tout"; else -> "Répéter" }, color = if (repeat != 0) theme.accent else Color(0xFFC9CBD4)) }
                }
                Text("${queue.size} titres dans la file", color = Color(0xFFC9CBD4), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(vertical = 4.dp))
            }
        }
        if (chooseTheme) {
            AlertDialog(onDismissRequest = { chooseTheme = false }, title = { Text("Thème du lecteur MP3") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        themes.forEachIndexed { index, option ->
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(option.top).clickable {
                                selected = index
                                prefs.edit().putInt("theme", index).apply()
                                chooseTheme = false
                            }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(36.dp).clip(CircleShape).background(option.accent), contentAlignment = Alignment.Center) {
                                    Text("♫", color = option.onAccent, fontSize = 18.sp)
                                }
                                Text(option.name, color = Color.White, modifier = Modifier.weight(1f).padding(horizontal = 12.dp), fontWeight = FontWeight.Medium)
                                if (index == selected) Text("✓", color = option.accent, fontSize = 20.sp)
                            }
                        }
                    }
                }, confirmButton = { TextButton(onClick = { chooseTheme = false }) { Text("Fermer") } })
        }
        if (renameOpen) {
            AlertDialog(onDismissRequest = { if (!savingTitle) renameOpen = false },
                title = { Text("Renommer le titre") },
                text = {
                    Column {
                        OutlinedTextField(value = draftTitle, onValueChange = { draftTitle = it.take(500) },
                            label = { Text("Nouveau titre") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Text("Le fichier audio et son nom d'origine sont conservés.", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { rename(null) }, enabled = !savingTitle) { Text("Rétablir le titre d'origine") }
                    }
                },
                dismissButton = { TextButton(onClick = { renameOpen = false }, enabled = !savingTitle) { Text("Annuler") } },
                confirmButton = { TextButton(onClick = { rename(draftTitle) }, enabled = !savingTitle && draftTitle.isNotBlank()) { Text("Enregistrer") } })
        }
        if (confirmTrash) {
            AlertDialog(onDismissRequest = { confirmTrash = false }, title = { Text("Mettre dans la corbeille ?") },
                text = { Text(shownSong.title + "\nCe fichier sera retiré du lecteur après validation Android.") },
                dismissButton = { TextButton(onClick = { confirmTrash = false }) { Text("Annuler") } },
                confirmButton = { TextButton(onClick = {
                    confirmTrash = false
                    val uri = ImadLocalLibrary.localUri(song.id)
                    if (uri != null && Build.VERSION.SDK_INT >= 30 && pendingTrash == null) {
                        try {
                            val request = MediaStore.createTrashRequest(context.contentResolver, listOf(uri), true)
                            pendingTrash = song.id
                            trash.launch(IntentSenderRequest.Builder(request.intentSender).build())
                        } catch (_: Exception) {
                            pendingTrash = null
                            Toast.makeText(context, "Suppression impossible", Toast.LENGTH_SHORT).show()
                        }
                    } else Toast.makeText(context, "Suppression non prise en charge", Toast.LENGTH_SHORT).show()
                }) { Text("Supprimer", color = Color(0xFFFF777F)) } })
        }
    }
}

@Composable
private fun LocalRoundControl(symbol: String, description: String, bg: Color, fg: Color, size: Int, click: () -> Unit) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(bg).clickable(onClick = click)
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        Text(symbol, color = fg, fontSize = if (size > 60) 30.sp else 23.sp, fontWeight = FontWeight.Bold)
    }
}

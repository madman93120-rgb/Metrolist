package com.metrolist.android.ui.screens

import android.app.Activity
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metrolist.android.LocalMiniPlayerBottomInset
import com.metrolist.android.library.ImadLocalLibrary
import com.metrolist.android.playback.LocalPlayerConnection
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.ui.icons.MetrolistIcons
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneMusicScreen(onBackClick: () -> Unit) {
    val context = LocalContext.current
    val database: MusicDatabase = koinInject()
    val player = LocalPlayerConnection.current
    val scope = rememberCoroutineScope()
    val miniInset = LocalMiniPlayerBottomInset.current
    var revision by remember { mutableIntStateOf(0) }
    var songs by remember { mutableStateOf<List<SongItem>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<SongItem?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { revision++ }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val removed = pending
        pending = null
        if (result.resultCode == Activity.RESULT_OK && removed != null) {
            scope.launch {
                database.dao().inLibrary(removed.id, null)
                revision++
            }
        }
    }
    DisposableEffect(context) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { revision++ }
        }
        context.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    LaunchedEffect(revision) {
        loading = true
        error = null
        try {
            songs = ImadLocalLibrary.phoneSongs(context, database)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            error = e.message ?: "Lecture de la bibliothèque impossible"
        } finally { loading = false }
    }
    val metadataRevision by com.metrolist.shared.state.SongMetadataState.revision.collectAsState()
    val shown = remember(songs, query, metadataRevision) {
        songs.map { com.metrolist.shared.state.SongMetadataState.apply(it) }.filter { song -> song.title.contains(query, true) || song.artists.any { it.name.contains(query, true) } }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Musique du téléphone") }, navigationIcon = {
            IconButton(onClick = onBackClick) {
                Icon(MetrolistIcons.AutoMirrored.Filled.ArrowBack, "Retour")
            }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!ImadLocalLibrary.allowed(context)) {
                Button(onClick = { permission.launch(ImadLocalLibrary.permission()) }) { Text("Autoriser les fichiers audio") }
            }
            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text("Rechercher un morceau") }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${shown.size} / ${songs.size} titres", Modifier.weight(1f))
                TextButton(onClick = { revision++ }) { Text("Actualiser") }
            }
            Text("Derniers ajouts en premier", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelMedium)
            Row(Modifier.padding(horizontal = 12.dp)) {
                TextButton(enabled = shown.isNotEmpty(), onClick = { player?.playQueue(shown, 0, "Musique du téléphone", finite = true) }) { Text("Tout lire") }
                TextButton(enabled = shown.isNotEmpty(), onClick = { player?.shuffleQueue(shown, "Musique du téléphone", finite = true) }) { Text("Aléatoire") }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp)) }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = miniInset + 12.dp)) {
                itemsIndexed(shown, key = { _, song -> song.id }) { index, song ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { player?.playQueue(shown, index, "Musique du téléphone", finite = true) }.padding(vertical = 12.dp)) {
                            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(song.artists.joinToString { it.name }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(modifier = Modifier.semantics { contentDescription = "Supprimer le morceau" }, enabled = pending == null, onClick = {
                            val uri = ImadLocalLibrary.localUri(song.id)
                            if (uri != null && Build.VERSION.SDK_INT >= 30) {
                                try {
                                    val request = MediaStore.createTrashRequest(context.contentResolver, listOf(uri), true)
                                    pending = song
                                    trash.launch(IntentSenderRequest.Builder(request.intentSender).build())
                                } catch (e: Exception) {
                                    pending = null
                                    Toast.makeText(context, "Suppression impossible", Toast.LENGTH_SHORT).show()
                                }
                            } else Toast.makeText(context, "Suppression non prise en charge", Toast.LENGTH_SHORT).show()
                        }) { Text("×", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.headlineSmall) }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

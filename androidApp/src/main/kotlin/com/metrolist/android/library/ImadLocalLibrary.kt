package com.metrolist.android.library

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.collectionPlayCounts
import com.metrolist.shared.db.withDatabaseTransaction
import com.metrolist.shared.db.entities.SongEntity
import com.metrolist.shared.db.entities.ArtistEntity
import com.metrolist.shared.db.entities.SongArtistMap
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import org.json.JSONObject

object ImadLocalLibrary {
    private const val PREFIX = "local_imad_"
    private const val PREFS = "imad_legacy_counts"
    fun permission(): String = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    fun allowed(context: Context) = context.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun id(number: Long) = PREFIX + number
    private fun uri(number: Long) = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, number)
    data class Local(val id: String, val mediaId: Long, val title: String, val artist: String, val duration: Int, val addedAt: Long)
    private fun scan(context: Context): List<Local> {
        if (!allowed(context)) return emptyList()
        val out = mutableListOf<Local>()
        context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf("_id", "title", "artist", "_display_name", "duration", "date_added"),
            null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val n = c.getLong(0)
                val title = c.getString(1)?.takeIf { it.isNotBlank() } ?: c.getString(3)?.substringBeforeLast(".") ?: "Audio"
                val artist = c.getString(2)?.takeUnless { it == "<unknown>" }.orEmpty()
                out += Local(id(n), n, title, artist, (c.getLong(4) / 1000).toInt(), c.getLong(5))
            }
        }
        return out
    }
    suspend fun refresh(context: Context, database: MusicDatabase): Int = withContext(Dispatchers.IO) {
        if (!allowed(context)) return@withContext 0
        val local = scan(context)
        val now = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        database.withDatabaseTransaction {
            val dao = database.dao()
            val old = dao.getSongsByIds(local.map { it.id }).associateBy { it.id }
            val songs = local.map { row ->
                val base = old[row.id]?.song ?: SongEntity(id = row.id, title = row.title)
                base.copy(title = row.title, duration = row.duration, isLocal = true, inLibrary = base.inLibrary ?: now)
            }
            dao.upsertSongEntities(songs)
            val artists = local.filter { it.artist.isNotBlank() }.associateBy { "imad-artist:" + it.artist }
            dao.upsertArtistEntities(artists.map { (key,row) -> ArtistEntity(id = key, name = row.artist, isLocal = true) })
            dao.upsertSongArtists(local.filter { it.artist.isNotBlank() }.map { SongArtistMap(it.id,"imad-artist:" + it.artist,0) })
        }
        local.size
    }
    suspend fun phoneSongs(context: Context, database: MusicDatabase): List<SongItem> = withContext(Dispatchers.IO) {
        if (!allowed(context)) return@withContext emptyList()
        refresh(context, database)
        val rows = scan(context).sortedWith(compareByDescending<Local> { it.addedAt }.thenByDescending { it.mediaId })
        val stored = database.dao().getSongsByIds(rows.map { it.id }).associateBy { it.id }
        rows.mapNotNull { stored[it.id]?.toSongItem() }
    }
    fun localUri(songId: String): Uri? =
        songId.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.toLongOrNull()?.let { uri(it) }
    suspend fun renameTitle(database: MusicDatabase, songId: String, title: String?): SongItem = withContext(Dispatchers.IO) {
        require(localUri(songId) != null)
        val clean = title?.trim()?.takeIf { it.isNotBlank() }
        require(clean == null || clean.length <= 500)
        database.withDatabaseTransaction {
            val dao = database.dao()
            val old = requireNotNull(dao.getSongById(songId))
            require(old.song.isLocal)
            dao.upsertSongEntity(old.song.copy(customTitle = clean))
        }
        requireNotNull(database.dao().getSongById(songId)).toSongItem()
    }
    suspend fun resource(context: Context, songId: String): PlaybackResource? = withContext(Dispatchers.IO) {
        if (!songId.startsWith(PREFIX) || !allowed(context)) return@withContext null
        val mediaId = songId.removePrefix(PREFIX).toLongOrNull() ?: return@withContext null
        val u = uri(mediaId)
        try {
            context.contentResolver.openAssetFileDescriptor(u,"r")?.use {
                PlaybackResource(videoId = songId, url = u.toString(), headers = emptyMap(),
                    loudnessDb = null, expiresAt = null, contentLengthBytes = it.length.takeIf { size -> size >= 0 },
                    mimeType = context.contentResolver.getType(u), clientName = "local", profileId = "imad-local",
                    requireBoundedRange = false)
            }
        } catch (_: Exception) { null }
    }
    suspend fun importCounts(context: Context, database: MusicDatabase, document: Uri): Pair<Int, Int> = withContext(Dispatchers.IO) {
        require(allowed(context)) { "Autorise la lecture audio avant l'import." }
        val text = context.contentResolver.openInputStream(document)?.bufferedReader()?.use { it.readText() } ?: error("Fichier inaccessible")
        val data = JSONObject(text).getJSONArray("tracks")
        val available = scan(context).associateBy { it.mediaId }
        val map = linkedMapOf<String, Int>()
        var unmatched = 0
        for (i in 0 until data.length()) {
            val row = data.getJSONObject(i)
            val n = row.getLong("media_id")
            val count = row.getInt("launch_count")
            val current = available[n]
            if (current == null || current.title != row.getString("title") || count !in 1..1000000) { unmatched++; continue }
            map[id(n)] = count
        }
        require(map.isNotEmpty()) { "Aucun morceau correspondant." }
        refresh(context, database)
        val editor = prefs(context).edit()
        map.forEach { (key,count) -> editor.putInt(key,count) }
        check(editor.commit())
        map.size to map.values.sum()
    }
    suspend fun top(context: Context, database: MusicDatabase): List<SongItem> {
        val legacy = prefs(context).all.mapNotNull { (key,value) -> (value as? Int)?.let { key to it } }.toMap()
        val new = database.collectionPlayCounts().first()
        val combined = (legacy.keys + new.keys).associateWith { (legacy[it] ?: 0) + (new[it] ?: 0) }
        val localIds = withContext(Dispatchers.IO) { scan(context).mapTo(hashSetOf()) { it.id } }
        val ranked = combined.entries.filter { !it.key.startsWith(PREFIX) || it.key in localIds }
            .sortedWith(compareByDescending<Map.Entry<String,Int>> { it.value }.thenBy { it.key })
            .take(100)
        val stored = database.dao().getSongsByIds(ranked.map { it.key }).associateBy { it.id }
        return ranked.mapNotNull { (key,count) -> stored[key]?.toSongItem()?.copy(playCountText = count.toString()) }
    }
}

package cloud.yhlee.tube.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import cloud.yhlee.tube.model.HistoryRecord
import cloud.yhlee.tube.model.LocalPlaylist
import cloud.yhlee.tube.model.SubscriptionRecord
import cloud.yhlee.tube.model.VideoItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class TubeDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val _subscriptions = MutableStateFlow<List<SubscriptionRecord>>(emptyList())
    val subscriptions: StateFlow<List<SubscriptionRecord>> = _subscriptions.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryRecord>>(emptyList())
    val history: StateFlow<List<HistoryRecord>> = _history.asStateFlow()

    private val _favorites = MutableStateFlow<List<VideoItem>>(emptyList())
    val favorites: StateFlow<List<VideoItem>> = _favorites.asStateFlow()

    private val _playlists = MutableStateFlow<List<LocalPlaylist>>(emptyList())
    val playlists: StateFlow<List<LocalPlaylist>> = _playlists.asStateFlow()

    private val _searchHistory = MutableStateFlow<List<String>>(emptyList())
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()

    init {
        refreshAllFlows()
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE subscriptions (
                channel_url TEXT PRIMARY KEY,
                channel_name TEXT NOT NULL,
                avatar_url TEXT NOT NULL DEFAULT '',
                subscriber_count INTEGER NOT NULL DEFAULT -1,
                subscribed_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE history (
                video_id TEXT PRIMARY KEY,
                url TEXT NOT NULL,
                title TEXT NOT NULL,
                uploader_name TEXT NOT NULL DEFAULT '',
                uploader_url TEXT NOT NULL DEFAULT '',
                thumbnail_url TEXT NOT NULL DEFAULT '',
                duration_sec INTEGER NOT NULL DEFAULT -1,
                position_ms INTEGER NOT NULL DEFAULT 0,
                watched_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_history_watched ON history(watched_at DESC)")

        db.execSQL(
            """
            CREATE TABLE favorites (
                video_id TEXT PRIMARY KEY,
                url TEXT NOT NULL,
                title TEXT NOT NULL,
                uploader_name TEXT NOT NULL DEFAULT '',
                uploader_url TEXT NOT NULL DEFAULT '',
                thumbnail_url TEXT NOT NULL DEFAULT '',
                duration_sec INTEGER NOT NULL DEFAULT -1,
                added_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE playlists (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE playlist_items (
                playlist_id INTEGER NOT NULL,
                video_id TEXT NOT NULL,
                url TEXT NOT NULL,
                title TEXT NOT NULL,
                uploader_name TEXT NOT NULL DEFAULT '',
                uploader_url TEXT NOT NULL DEFAULT '',
                thumbnail_url TEXT NOT NULL DEFAULT '',
                duration_sec INTEGER NOT NULL DEFAULT -1,
                added_at INTEGER NOT NULL,
                PRIMARY KEY (playlist_id, video_id),
                FOREIGN KEY (playlist_id) REFERENCES playlists(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE search_history (
                query TEXT PRIMARY KEY,
                searched_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Future schema migrations
    }

    fun refreshAllFlows() {
        _subscriptions.value = loadSubscriptions()
        _history.value = loadHistory()
        _favorites.value = loadFavorites()
        _playlists.value = loadPlaylists()
        _searchHistory.value = loadSearchHistory()
    }

    // ---- Subscriptions ----

    fun isSubscribed(channelUrl: String): Boolean {
        if (channelUrl.isBlank()) return false
        return _subscriptions.value.any { it.channelUrl == channelUrl }
    }

    fun toggleSubscription(
        channelUrl: String,
        channelName: String,
        avatarUrl: String,
        subscriberCount: Long = -1L
    ): Boolean {
        if (channelUrl.isBlank()) return false
        val subscribed = if (isSubscribed(channelUrl)) {
            writableDatabase.delete("subscriptions", "channel_url = ?", arrayOf(channelUrl))
            false
        } else {
            val cv = ContentValues().apply {
                put("channel_url", channelUrl)
                put("channel_name", channelName.ifBlank { "채널" })
                put("avatar_url", avatarUrl)
                put("subscriber_count", subscriberCount)
                put("subscribed_at", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("subscriptions", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            true
        }
        _subscriptions.value = loadSubscriptions()
        return subscribed
    }

    private fun loadSubscriptions(): List<SubscriptionRecord> {
        val list = mutableListOf<SubscriptionRecord>()
        readableDatabase.rawQuery(
            "SELECT channel_url, channel_name, avatar_url, subscriber_count, subscribed_at FROM subscriptions ORDER BY subscribed_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += SubscriptionRecord(
                    channelUrl = c.getString(0),
                    channelName = c.getString(1),
                    avatarUrl = c.getString(2),
                    subscriberCount = c.getLong(3),
                    subscribedAtMs = c.getLong(4)
                )
            }
        }
        return list
    }

    // ---- Watch History & Resume Position ----

    fun recordWatch(item: VideoItem, positionMs: Long = 0L) {
        if (item.videoId.isBlank()) return
        val cv = ContentValues().apply {
            put("video_id", item.videoId)
            put("url", item.url)
            put("title", item.title)
            put("uploader_name", item.uploaderName)
            put("uploader_url", item.uploaderUrl)
            put("thumbnail_url", item.thumbnailUrl)
            put("duration_sec", item.durationSec)
            put("position_ms", positionMs.coerceAtLeast(0L))
            put("watched_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        _history.value = loadHistory()
    }

    fun updateWatchPosition(videoId: String, positionMs: Long) {
        if (videoId.isBlank()) return
        val cv = ContentValues().apply {
            put("position_ms", positionMs.coerceAtLeast(0L))
            put("watched_at", System.currentTimeMillis())
        }
        val rows = writableDatabase.update("history", cv, "video_id = ?", arrayOf(videoId))
        if (rows > 0) {
            _history.value = loadHistory()
        }
    }

    fun getSavedPositionMs(videoId: String): Long {
        if (videoId.isBlank()) return 0L
        readableDatabase.rawQuery(
            "SELECT position_ms, duration_sec FROM history WHERE video_id = ?",
            arrayOf(videoId)
        ).use { c ->
            if (c.moveToFirst()) {
                val pos = c.getLong(0)
                val durMs = c.getLong(1) * 1000L
                // If finished within last 10 seconds, start from beginning
                if (durMs > 15_000L && pos >= durMs - 10_000L) return 0L
                return pos.coerceAtLeast(0L)
            }
        }
        return 0L
    }

    fun removeHistoryItem(videoId: String) {
        writableDatabase.delete("history", "video_id = ?", arrayOf(videoId))
        _history.value = loadHistory()
    }

    fun clearHistory() {
        writableDatabase.delete("history", null, null)
        _history.value = emptyList()
    }

    private fun loadHistory(): List<HistoryRecord> {
        val list = mutableListOf<HistoryRecord>()
        readableDatabase.rawQuery(
            "SELECT video_id, url, title, uploader_name, uploader_url, thumbnail_url, duration_sec, position_ms, watched_at FROM history ORDER BY watched_at DESC LIMIT 300",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += HistoryRecord(
                    videoId = c.getString(0),
                    url = c.getString(1),
                    title = c.getString(2),
                    uploaderName = c.getString(3),
                    uploaderUrl = c.getString(4),
                    thumbnailUrl = c.getString(5),
                    durationSec = c.getLong(6),
                    positionMs = c.getLong(7),
                    watchedAtMs = c.getLong(8)
                )
            }
        }
        return list
    }

    // ---- Favorites ----

    fun isFavorite(videoId: String): Boolean =
        videoId.isNotBlank() && _favorites.value.any { it.videoId == videoId }

    fun toggleFavorite(item: VideoItem): Boolean {
        if (item.videoId.isBlank()) return false
        val fav = if (isFavorite(item.videoId)) {
            writableDatabase.delete("favorites", "video_id = ?", arrayOf(item.videoId))
            false
        } else {
            val cv = ContentValues().apply {
                put("video_id", item.videoId)
                put("url", item.url)
                put("title", item.title)
                put("uploader_name", item.uploaderName)
                put("uploader_url", item.uploaderUrl)
                put("thumbnail_url", item.thumbnailUrl)
                put("duration_sec", item.durationSec)
                put("added_at", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("favorites", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            true
        }
        _favorites.value = loadFavorites()
        return fav
    }

    private fun loadFavorites(): List<VideoItem> {
        val list = mutableListOf<VideoItem>()
        readableDatabase.rawQuery(
            "SELECT video_id, url, title, uploader_name, uploader_url, thumbnail_url, duration_sec FROM favorites ORDER BY added_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += VideoItem(
                    videoId = c.getString(0),
                    url = c.getString(1),
                    title = c.getString(2),
                    uploaderName = c.getString(3),
                    uploaderUrl = c.getString(4),
                    thumbnailUrl = c.getString(5),
                    durationSec = c.getLong(6)
                )
            }
        }
        return list
    }

    // ---- Local Playlists ----

    fun createPlaylist(name: String): Long {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return -1L
        val cv = ContentValues().apply {
            put("name", trimmed)
            put("created_at", System.currentTimeMillis())
        }
        val id = writableDatabase.insert("playlists", null, cv)
        _playlists.value = loadPlaylists()
        return id
    }

    fun deletePlaylist(playlistId: Long) {
        writableDatabase.delete("playlists", "id = ?", arrayOf(playlistId.toString()))
        _playlists.value = loadPlaylists()
    }

    fun addVideoToPlaylist(playlistId: Long, item: VideoItem) {
        if (playlistId <= 0L || item.videoId.isBlank()) return
        val cv = ContentValues().apply {
            put("playlist_id", playlistId)
            put("video_id", item.videoId)
            put("url", item.url)
            put("title", item.title)
            put("uploader_name", item.uploaderName)
            put("uploader_url", item.uploaderUrl)
            put("thumbnail_url", item.thumbnailUrl)
            put("duration_sec", item.durationSec)
            put("added_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("playlist_items", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        _playlists.value = loadPlaylists()
    }

    fun removeVideoFromPlaylist(playlistId: Long, videoId: String) {
        writableDatabase.delete(
            "playlist_items",
            "playlist_id = ? AND video_id = ?",
            arrayOf(playlistId.toString(), videoId)
        )
        _playlists.value = loadPlaylists()
    }

    fun getPlaylistVideos(playlistId: Long): List<VideoItem> {
        val list = mutableListOf<VideoItem>()
        readableDatabase.rawQuery(
            "SELECT video_id, url, title, uploader_name, uploader_url, thumbnail_url, duration_sec FROM playlist_items WHERE playlist_id = ? ORDER BY added_at DESC",
            arrayOf(playlistId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list += VideoItem(
                    videoId = c.getString(0),
                    url = c.getString(1),
                    title = c.getString(2),
                    uploaderName = c.getString(3),
                    uploaderUrl = c.getString(4),
                    thumbnailUrl = c.getString(5),
                    durationSec = c.getLong(6)
                )
            }
        }
        return list
    }

    private fun loadPlaylists(): List<LocalPlaylist> {
        val list = mutableListOf<LocalPlaylist>()
        readableDatabase.rawQuery(
            """
            SELECT p.id, p.name, p.created_at,
                   (SELECT COUNT(*) FROM playlist_items pi WHERE pi.playlist_id = p.id) AS cnt,
                   COALESCE((SELECT thumbnail_url FROM playlist_items pi WHERE pi.playlist_id = p.id ORDER BY added_at DESC LIMIT 1), '') AS thumb
            FROM playlists p
            ORDER BY p.created_at DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                list += LocalPlaylist(
                    id = c.getLong(0),
                    name = c.getString(1),
                    createdAtMs = c.getLong(2),
                    itemCount = c.getInt(3),
                    thumbnailUrl = c.getString(4)
                )
            }
        }
        return list
    }

    // ---- Search History ----

    fun addSearchQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val cv = ContentValues().apply {
            put("query", trimmed)
            put("searched_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("search_history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        _searchHistory.value = loadSearchHistory()
    }

    fun removeSearchQuery(query: String) {
        writableDatabase.delete("search_history", "query = ?", arrayOf(query))
        _searchHistory.value = loadSearchHistory()
    }

    fun clearSearchHistory() {
        writableDatabase.delete("search_history", null, null)
        _searchHistory.value = emptyList()
    }

    private fun loadSearchHistory(): List<String> {
        val list = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT query FROM search_history ORDER BY searched_at DESC LIMIT 25",
            null
        ).use { c ->
            while (c.moveToNext()) list += c.getString(0)
        }
        return list
    }

    // ---- JSON Backup & Restore ----

    fun exportBackupJson(): String {
        val root = JSONObject()
        root.put("version", 1)
        root.put("exportedAt", System.currentTimeMillis())

        val subsArr = JSONArray()
        loadSubscriptions().forEach { s ->
            subsArr.put(JSONObject().apply {
                put("channelUrl", s.channelUrl)
                put("channelName", s.channelName)
                put("avatarUrl", s.avatarUrl)
                put("subscriberCount", s.subscriberCount)
                put("subscribedAtMs", s.subscribedAtMs)
            })
        }
        root.put("subscriptions", subsArr)

        val favsArr = JSONArray()
        loadFavorites().forEach { v ->
            favsArr.put(videoToJson(v))
        }
        root.put("favorites", favsArr)

        val playlistsArr = JSONArray()
        loadPlaylists().forEach { p ->
            val itemsArr = JSONArray()
            getPlaylistVideos(p.id).forEach { itemsArr.put(videoToJson(it)) }
            playlistsArr.put(JSONObject().apply {
                put("name", p.name)
                put("items", itemsArr)
            })
        }
        root.put("playlists", playlistsArr)

        return root.toString(2)
    }

    fun importBackupJson(rawJson: String): Int {
        val root = JSONObject(rawJson)
        var importedCount = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            val subs = root.optJSONArray("subscriptions")
            if (subs != null) {
                for (i in 0 until subs.length()) {
                    val o = subs.optJSONObject(i) ?: continue
                    val url = o.optString("channelUrl")
                    if (url.isBlank()) continue
                    val cv = ContentValues().apply {
                        put("channel_url", url)
                        put("channel_name", o.optString("channelName", "채널"))
                        put("avatar_url", o.optString("avatarUrl", ""))
                        put("subscriber_count", o.optLong("subscriberCount", -1L))
                        put("subscribed_at", o.optLong("subscribedAtMs", System.currentTimeMillis()))
                    }
                    db.insertWithOnConflict("subscriptions", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    importedCount++
                }
            }

            val favs = root.optJSONArray("favorites")
            if (favs != null) {
                for (i in 0 until favs.length()) {
                    val o = favs.optJSONObject(i) ?: continue
                    val vid = o.optString("videoId")
                    if (vid.isBlank()) continue
                    val cv = ContentValues().apply {
                        put("video_id", vid)
                        put("url", o.optString("url"))
                        put("title", o.optString("title"))
                        put("uploader_name", o.optString("uploaderName"))
                        put("uploader_url", o.optString("uploaderUrl"))
                        put("thumbnail_url", o.optString("thumbnailUrl"))
                        put("duration_sec", o.optLong("durationSec", -1L))
                        put("added_at", System.currentTimeMillis())
                    }
                    db.insertWithOnConflict("favorites", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                    importedCount++
                }
            }

            val playlists = root.optJSONArray("playlists")
            if (playlists != null) {
                for (i in 0 until playlists.length()) {
                    val po = playlists.optJSONObject(i) ?: continue
                    val pName = po.optString("name").trim()
                    if (pName.isEmpty()) continue
                    val pId = db.insert("playlists", null, ContentValues().apply {
                        put("name", pName)
                        put("created_at", System.currentTimeMillis())
                    })
                    val items = po.optJSONArray("items") ?: continue
                    for (j in 0 until items.length()) {
                        val vo = items.optJSONObject(j) ?: continue
                        val vid = vo.optString("videoId")
                        if (vid.isBlank()) continue
                        db.insertWithOnConflict("playlist_items", null, ContentValues().apply {
                            put("playlist_id", pId)
                            put("video_id", vid)
                            put("url", vo.optString("url"))
                            put("title", vo.optString("title"))
                            put("uploader_name", vo.optString("uploaderName"))
                            put("uploader_url", vo.optString("uploaderUrl"))
                            put("thumbnail_url", vo.optString("thumbnailUrl"))
                            put("duration_sec", vo.optLong("durationSec", -1L))
                            put("added_at", System.currentTimeMillis())
                        }, SQLiteDatabase.CONFLICT_REPLACE)
                        importedCount++
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshAllFlows()
        return importedCount
    }

    private fun videoToJson(v: VideoItem): JSONObject = JSONObject().apply {
        put("videoId", v.videoId)
        put("url", v.url)
        put("title", v.title)
        put("uploaderName", v.uploaderName)
        put("uploaderUrl", v.uploaderUrl)
        put("thumbnailUrl", v.thumbnailUrl)
        put("durationSec", v.durationSec)
    }

    companion object {
        private const val DB_NAME = "yhtube_local.db"
        private const val DB_VERSION = 1
    }
}

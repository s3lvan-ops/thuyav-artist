package com.thuyav.artist

import android.app.Application
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class BgItem(val id: Long, val bitmap: Bitmap)

class CharItem(val id: Long, val sticker: Bitmap?, val move: Move, val failed: Boolean = false) {
    val processing get() = sticker == null && !failed
    fun copy(sticker: Bitmap? = this.sticker, move: Move = this.move, failed: Boolean = this.failed) =
        CharItem(id, sticker, move, failed)
}

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    private val main = Handler(Looper.getMainLooper())
    private var nextId = 1L

    var songUri by mutableStateOf<Uri?>(null)
        private set
    var songName by mutableStateOf("")
        private set
    var songStatus by mutableStateOf("")
        private set
    var analyzing by mutableStateOf(false)
        private set
    var beats by mutableStateOf(DoubleArray(0))
        private set

    val backgrounds = mutableStateListOf<BgItem>()
    val characters = mutableStateListOf<CharItem>()

    var zoomOn by mutableStateOf(true)
    var shakeOn by mutableStateOf(true)
    var danceOn by mutableStateOf(true)

    var playing by mutableStateOf(false)
        private set
    var exporting by mutableStateOf(false)
        private set
    var exportProgress by mutableStateOf(0f)
        private set
    var message by mutableStateOf("")
        private set

    private var player: MediaPlayer? = null

    // ---------- Song ----------

    fun setSong(uri: Uri) {
        releasePlayer()
        songUri = uri
        songName = displayName(uri)
        beats = DoubleArray(0)
        analyzing = true
        songStatus = "Beat kandupidikkuren…"
        try {
            player = MediaPlayer().apply {
                setDataSource(ctx, uri)
                prepare()
                setOnCompletionListener { this@EditorViewModel.playing = false }
            }
        } catch (_: Exception) {
            player = null
        }
        viewModelScope.launch {
            try {
                val r = withContext(Dispatchers.Default) { BeatDetector.analyze(ctx, uri) }
                if (songUri != uri) return@launch
                beats = r.beats
                songStatus = "${r.beats.size} beats • ${r.bpm.roundToInt()} BPM • ${formatTime(r.durationSec)}"
            } catch (e: Exception) {
                if (songUri != uri) return@launch
                songStatus = "Indha song-a read panna mudiyala (${e.message ?: "error"})"
                songUri = null
                releasePlayer()
            } finally {
                if (songUri == uri || songUri == null) analyzing = false
            }
        }
    }

    fun togglePlay() {
        val p = player ?: return
        if (playing) {
            p.pause()
            playing = false
        } else {
            p.start()
            playing = true
        }
    }

    fun currentTime(): Double {
        val p = player ?: return 0.0
        return try {
            p.currentPosition / 1000.0
        } catch (_: Exception) {
            0.0
        }
    }

    private fun releasePlayer() {
        player?.release()
        player = null
        playing = false
    }

    // ---------- Background images ----------

    fun addBackgrounds(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            for (u in uris) {
                try {
                    val bmp = withContext(Dispatchers.IO) { ImageLoader.load(ctx, u, 1600) }
                    backgrounds.add(BgItem(nextId++, bmp))
                } catch (_: Exception) {
                    message = "Oru image open aagala"
                }
            }
        }
    }

    fun moveBackground(index: Int, delta: Int) = moveItem(backgrounds, index, delta)

    fun removeBackground(index: Int) {
        if (index in backgrounds.indices) backgrounds.removeAt(index)
    }

    // ---------- Characters ----------

    fun addCharacters(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val jobs = uris.map { u ->
            val item = CharItem(nextId++, null, Move.entries[characters.size % Move.entries.size])
            characters.add(item)
            item.id to u
        }
        viewModelScope.launch {
            for ((id, u) in jobs) {
                val sticker = try {
                    withContext(Dispatchers.Default) { StickerMaker.make(ctx, u) }
                } catch (_: Exception) {
                    null
                }
                val i = characters.indexOfFirst { it.id == id }
                if (i >= 0) {
                    characters[i] = if (sticker != null) characters[i].copy(sticker = sticker)
                    else characters[i].copy(failed = true)
                }
            }
        }
    }

    fun setMove(index: Int, move: Move) {
        if (index in characters.indices) characters[index] = characters[index].copy(move = move)
    }

    fun moveCharacter(index: Int, delta: Int) = moveItem(characters, index, delta)

    fun removeCharacter(index: Int) {
        if (index in characters.indices) characters.removeAt(index)
    }

    private fun <T> moveItem(list: MutableList<T>, index: Int, delta: Int) {
        val to = index + delta
        if (index !in list.indices || to !in list.indices) return
        val item = list.removeAt(index)
        list.add(to, item)
    }

    // ---------- Preview / export ----------

    fun scene(): Scene = Scene(
        backgrounds = backgrounds.map { it.bitmap },
        characters = characters.mapNotNull { c -> c.sticker?.let { Sprite(it, c.move) } },
        clock = BeatClock(beats),
        zoom = zoomOn,
        shake = shakeOn,
        dance = danceOn,
    )

    val stickersBusy get() = characters.any { it.processing }

    fun export() {
        val uri = songUri
        when {
            uri == null -> {
                message = "Mudhalla song select pannunga"
                return
            }
            analyzing -> {
                message = "Beat innum ready aagala, konjam wait pannunga"
                return
            }
            stickersBusy -> {
                message = "Stickers innum ready aagala, konjam wait pannunga"
                return
            }
            backgrounds.isEmpty() && characters.isEmpty() -> {
                message = "Images select pannunga"
                return
            }
        }
        if (playing) togglePlay()
        val scene = scene()
        exporting = true
        exportProgress = 0f
        message = "Video ready pannuren…"
        viewModelScope.launch {
            try {
                val exporter = VideoExporter(ctx)
                val name = "ThuyavArtist_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
                withContext(Dispatchers.IO) {
                    val file = exporter.export(uri!!, scene) { p -> main.post { exportProgress = p } }
                    exporter.saveToGallery(file, name)
                }
                message = "Save aachu: Movies/Thuyav Artist/$name"
            } catch (e: Exception) {
                message = "Save fail aachu: ${e.message ?: "error"}"
            } finally {
                exporting = false
            }
        }
    }

    private fun displayName(uri: Uri): String {
        return try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: "Song"
        } catch (_: Exception) {
            "Song"
        }
    }

    private fun formatTime(sec: Double): String {
        val s = sec.roundToInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    override fun onCleared() {
        releasePlayer()
        super.onCleared()
    }
}

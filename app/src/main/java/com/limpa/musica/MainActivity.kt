package com.limpa.musica

import android.Manifest
import android.content.ComponentName
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val folder: String,
    val track: Int,
    val uri: Uri
) {
    fun toItem(): MediaItem = MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(Uri.parse("content://media/external/audio/albumart/$albumId"))
                .build()
        )
        .build()
}

data class Group(val title: String, val sub: String, val songs: List<Song>)

fun fmt(ms: Long): String {
    val s = ms / 1000
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

class MainActivity : ComponentActivity() {
    private var songs by mutableStateOf(listOf<Song>())
    private var playing by mutableStateOf(false)
    private var nowId by mutableStateOf("")
    private var nowTitle by mutableStateOf("")
    private var nowArtist by mutableStateOf("")
    private var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    private var shuffle by mutableStateOf(false)
    private var controller: MediaController? = null

    private val perms = if (Build.VERSION.SDK_INT >= 33)
        arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    else
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private val askPerms =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { load() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        askPerms.launch(perms)

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener({
            try {
                val c = future.get()
                controller = c
                c.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        sync(player)
                    }
                })
                sync(c)
            } catch (e: Exception) {
            }
        }, ContextCompat.getMainExecutor(this))

        setContent { App() }
    }

    override fun onStart() {
        super.onStart()
        load()
    }

    override fun onDestroy() {
        controller?.release()
        super.onDestroy()
    }

    private fun sync(p: Player) {
        playing = p.isPlaying
        nowId = p.currentMediaItem?.mediaId ?: ""
        nowTitle = p.mediaMetadata.title?.toString() ?: ""
        nowArtist = p.mediaMetadata.artist?.toString() ?: ""
        repeat = p.repeatMode
        shuffle = p.shuffleModeEnabled
    }

    private fun load() {
        Thread {
            val list = query()
            runOnUiThread { songs = list }
        }.start()
    }

    private fun nz(s: String?, d: String): String =
        if (s == null || s.isBlank() || s == "<unknown>") d else s

    private fun query(): List<Song> {
        val out = ArrayList<Song>()
        val coll = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.TRACK
        )
        try {
            contentResolver.query(
                coll, proj, "${MediaStore.Audio.Media.DURATION} >= 30000", null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    out.add(
                        Song(
                            id = id,
                            title = nz(c.getString(1), "Sem título"),
                            artist = nz(c.getString(2), "Artista desconhecido"),
                            album = nz(c.getString(3), "Álbum desconhecido"),
                            albumId = c.getLong(4),
                            folder = c.getString(5) ?: "",
                            track = c.getInt(6),
                            uri = ContentUris.withAppendedId(coll, id)
                        )
                    )
                }
            }
        } catch (e: Exception) {
        }
        out.sortBy { it.title.lowercase() }
        return out
    }

    private fun play(list: List<Song>, index: Int) {
        val c = controller ?: return
        c.setMediaItems(list.map { it.toItem() }, index, 0L)
        c.prepare()
        c.play()
    }

    private fun toggle() {
        val c = controller ?: return
        if (c.isPlaying) {
            c.pause()
        } else {
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(0)
            c.play()
        }
    }

    private fun toggleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    private fun toggleShuffle() {
        val c = controller ?: return
        c.shuffleModeEnabled = !c.shuffleModeEnabled
    }

    @Composable
    private fun App() {
        val colors = if (isSystemInDarkTheme()) darkColorScheme(
            primary = Color(0xFF5EEAD4),
            background = Color(0xFF0E0E0E),
            surface = Color(0xFF0E0E0E),
            onBackground = Color(0xFFEDEDED),
            onSurface = Color(0xFFEDEDED),
            surfaceVariant = Color(0xFF222222),
            onSurfaceVariant = Color(0xFF9A9A9A)
        ) else lightColorScheme(
            primary = Color(0xFF0F766E),
            background = Color.White,
            surface = Color.White,
            onBackground = Color(0xFF111111),
            onSurface = Color(0xFF111111),
            surfaceVariant = Color(0xFFF0F0F0),
            onSurfaceVariant = Color(0xFF6B6B6B)
        )
        MaterialTheme(colorScheme = colors) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Tela()
            }
        }
    }

    @Composable
    private fun Tela() {
        var tab by remember { mutableIntStateOf(0) }
        var open by remember { mutableStateOf<Group?>(null) }
        var full by remember { mutableStateOf(false) }
        BackHandler(enabled = open != null && !full) { open = null }

        val albums = remember(songs) {
            songs.groupBy { it.albumId }.values.map { l ->
                Group(
                    l[0].album,
                    "${l[0].artist} · ${l.size} músicas",
                    l.sortedWith(compareBy<Song>({ it.track }, { it.title.lowercase() }))
                )
            }.sortedBy { it.title.lowercase() }
        }
        val artists = remember(songs) {
            songs.groupBy { it.artist }.map { (k, l) ->
                Group(
                    k,
                    "${l.size} músicas",
                    l.sortedWith(compareBy<Song>({ it.album.lowercase() }, { it.track }, { it.title.lowercase() }))
                )
            }.sortedBy { it.title.lowercase() }
        }
        val folders = remember(songs) {
            songs.groupBy { it.folder }.map { (k, l) ->
                Group(
                    k.trimEnd('/').substringAfterLast('/').ifEmpty { "Raiz" },
                    "${l.size} músicas · ${k.trimEnd('/')}",
                    l
                )
            }.sortedBy { it.title.lowercase() }
        }

        val c = MaterialTheme.colorScheme
        if (full && nowId.isNotEmpty()) {
            Cheio { full = false }
        } else {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                val g = open
                if (g == null) {
                    Text(
                        "Música",
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 8.dp)
                    )
                    TabRow(selectedTabIndex = tab) {
                        listOf("Músicas", "Álbuns", "Artistas", "Pastas").forEachIndexed { i, t ->
                            Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t, maxLines = 1) })
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconBtn("back") { open = null }
                        Column(Modifier.weight(1f)) {
                            Text(
                                g.title, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                g.sub, fontSize = 13.sp, color = c.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Box(Modifier.weight(1f)) {
                    when {
                        songs.isEmpty() -> Empty()
                        g != null -> SongList(g.songs)
                        tab == 0 -> SongList(songs)
                        tab == 1 -> GroupList(albums) { open = it }
                        tab == 2 -> GroupList(artists) { open = it }
                        else -> GroupList(folders) { open = it }
                    }
                }

                if (nowId.isNotEmpty()) MiniPlayer { full = true } else Spacer(Modifier.navigationBarsPadding())
            }
        }
    }

    @Composable
    private fun Cheio(onClose: () -> Unit) {
        val c = MaterialTheme.colorScheme
        BackHandler { onClose() }

        var pos by remember { mutableLongStateOf(0L) }
        var dur by remember { mutableLongStateOf(0L) }
        var drag by remember { mutableStateOf<Float?>(null) }

        LaunchedEffect(Unit) {
            while (true) {
                val ct = controller
                if (ct != null) {
                    pos = ct.currentPosition
                    dur = ct.duration.coerceAtLeast(0L)
                }
                delay(250)
            }
        }

        val capa by produceState<ImageBitmap?>(null, nowId) {
            value = withContext(Dispatchers.IO) {
                try {
                    val u = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, nowId.toLong()
                    )
                    contentResolver.loadThumbnail(u, android.util.Size(800, 800), null).asImageBitmap()
                } catch (e: Exception) {
                    null
                }
            }
        }

        val max = maxOf(dur.toFloat(), 1f)
        val atual = (drag ?: pos.toFloat()).coerceIn(0f, max)

        Column(
            Modifier.fillMaxSize()
                .background(c.background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconBtn("down") { onClose() }
                Spacer(Modifier.weight(1f))
                Text("Tocando agora", fontSize = 14.sp, color = c.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.size(48.dp))
            }
            Spacer(Modifier.height(16.dp))

            Box(
                Modifier.fillMaxWidth().aspectRatio(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                val img = capa
                if (img != null) {
                    Image(
                        bitmap = img,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text("♪", fontSize = 96.sp, color = c.onSurfaceVariant)
                }
            }

            Spacer(Modifier.height(28.dp))
            Text(
                nowTitle, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(4.dp))
            Text(
                nowArtist, fontSize = 16.sp, color = c.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(20.dp))

            Slider(
                value = atual,
                onValueChange = { drag = it },
                onValueChangeFinished = {
                    drag?.let { controller?.seekTo(it.toLong()) }
                    drag = null
                },
                valueRange = 0f..max,
                colors = SliderDefaults.colors(
                    thumbColor = c.primary,
                    activeTrackColor = c.primary,
                    inactiveTrackColor = c.onSurfaceVariant.copy(alpha = 0.3f)
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                Text(fmt(atual.toLong()), fontSize = 13.sp, color = c.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text(fmt(dur), fontSize = 13.sp, color = c.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape).clickable { toggleShuffle() },
                    contentAlignment = Alignment.Center
                ) {
                    Ico("shuffle", if (shuffle) c.primary else c.onSurfaceVariant, 26.dp)
                }
                IconBtn("prev") { controller?.seekToPrevious() }
                Box(
                    Modifier.size(72.dp).clip(CircleShape).background(c.primary)
                        .clickable { toggle() },
                    contentAlignment = Alignment.Center
                ) {
                    Ico(if (playing) "pause" else "play", c.background, 36.dp)
                }
                IconBtn("next") { controller?.seekToNext() }
                Box(
                    Modifier.size(48.dp).clip(CircleShape).clickable { toggleRepeat() },
                    contentAlignment = Alignment.Center
                ) {
                    Ico(
                        "repeat",
                        if (repeat == Player.REPEAT_MODE_OFF) c.onSurfaceVariant else c.primary,
                        26.dp
                    )
                    if (repeat == Player.REPEAT_MODE_ONE) {
                        Text("1", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = c.primary)
                    }
                }
            }
        }
    }

    @Composable
    private fun SongList(list: List<Song>) {
        val c = MaterialTheme.colorScheme
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(list, key = { _, s -> s.id }) { i, s ->
                val atual = s.id.toString() == nowId
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { play(list, i) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            s.title,
                            color = if (atual) c.primary else c.onBackground,
                            fontWeight = if (atual) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${s.artist} · ${s.album}",
                            fontSize = 13.sp, color = c.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun GroupList(list: List<Group>, onOpen: (Group) -> Unit) {
        val c = MaterialTheme.colorScheme
        LazyColumn(Modifier.fillMaxSize()) {
            items(list) { g ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { onOpen(g) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(44.dp).clip(CircleShape).background(c.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(g.title.take(1).uppercase(), fontWeight = FontWeight.Bold, color = c.primary)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(g.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            g.sub, fontSize = 13.sp, color = c.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun Empty() {
        val c = MaterialTheme.colorScheme
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Nenhuma música encontrada", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                "Permita o acesso aos áudios e toque em Atualizar. Se o pedido não aparecer, ative em Configurações > Apps > Música Limpa > Permissões.",
                color = c.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = { askPerms.launch(perms) }) { Text("Atualizar") }
        }
    }

    @Composable
    private fun MiniPlayer(onOpen: () -> Unit) {
        val c = MaterialTheme.colorScheme
        Row(
            Modifier.fillMaxWidth()
                .background(c.surfaceVariant)
                .clickable { onOpen() }
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(nowTitle, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    nowArtist, fontSize = 13.sp, color = c.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            IconBtn("prev") { controller?.seekToPrevious() }
            IconBtn(if (playing) "pause" else "play") { toggle() }
            IconBtn("next") { controller?.seekToNext() }
        }
    }

    @Composable
    private fun IconBtn(kind: String, onClick: () -> Unit) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Ico(kind, MaterialTheme.colorScheme.onBackground, 28.dp)
        }
    }
}

@Composable
fun Ico(kind: String, color: Color, s: Dp = 24.dp) {
    Canvas(Modifier.size(s)) {
        val w = size.width
        val h = size.height
        val sw = w * 0.09f
        when (kind) {
            "play" -> drawPath(
                Path().apply {
                    moveTo(w * .3f, h * .2f); lineTo(w * .8f, h * .5f); lineTo(w * .3f, h * .8f); close()
                }, color
            )
            "pause" -> {
                drawRect(color, Offset(w * .25f, h * .2f), Size(w * .18f, h * .6f))
                drawRect(color, Offset(w * .57f, h * .2f), Size(w * .18f, h * .6f))
            }
            "next" -> {
                drawPath(
                    Path().apply {
                        moveTo(w * .2f, h * .25f); lineTo(w * .65f, h * .5f); lineTo(w * .2f, h * .75f); close()
                    }, color
                )
                drawRect(color, Offset(w * .7f, h * .25f), Size(w * .1f, h * .5f))
            }
            "prev" -> {
                drawPath(
                    Path().apply {
                        moveTo(w * .8f, h * .25f); lineTo(w * .35f, h * .5f); lineTo(w * .8f, h * .75f); close()
                    }, color
                )
                drawRect(color, Offset(w * .2f, h * .25f), Size(w * .1f, h * .5f))
            }
            "back" -> {
                drawLine(color, Offset(w * .65f, h * .2f), Offset(w * .3f, h * .5f), w * .1f, StrokeCap.Round)
                drawLine(color, Offset(w * .3f, h * .5f), Offset(w * .65f, h * .8f), w * .1f, StrokeCap.Round)
            }
            "down" -> {
                drawLine(color, Offset(w * .2f, h * .38f), Offset(w * .5f, h * .66f), w * .1f, StrokeCap.Round)
                drawLine(color, Offset(w * .5f, h * .66f), Offset(w * .8f, h * .38f), w * .1f, StrokeCap.Round)
            }
            "repeat" -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * .15f, h * .28f),
                    size = Size(w * .7f, h * .44f),
                    cornerRadius = CornerRadius(h * .16f),
                    style = Stroke(width = sw)
                )
                drawPath(
                    Path().apply {
                        moveTo(w * .58f, h * .12f); lineTo(w * .8f, h * .28f); lineTo(w * .58f, h * .44f); close()
                    }, color
                )
                drawPath(
                    Path().apply {
                        moveTo(w * .42f, h * .56f); lineTo(w * .2f, h * .72f); lineTo(w * .42f, h * .88f); close()
                    }, color
                )
            }
            "shuffle" -> {
                drawPath(
                    path = Path().apply {
                        moveTo(w * .1f, h * .3f); lineTo(w * .33f, h * .3f)
                        lineTo(w * .62f, h * .7f); lineTo(w * .78f, h * .7f)
                    },
                    color = color,
                    style = Stroke(width = sw)
                )
                drawPath(
                    path = Path().apply {
                        moveTo(w * .1f, h * .7f); lineTo(w * .33f, h * .7f)
                        lineTo(w * .62f, h * .3f); lineTo(w * .78f, h * .3f)
                    },
                    color = color,
                    style = Stroke(width = sw)
                )
                drawPath(
                    Path().apply {
                        moveTo(w * .76f, h * .16f); lineTo(w * .94f, h * .3f); lineTo(w * .76f, h * .44f); close()
                    }, color
                )
                drawPath(
                    Path().apply {
                        moveTo(w * .76f, h * .56f); lineTo(w * .94f, h * .7f); lineTo(w * .76f, h * .84f); close()
                    }, color
                )
            }
            else -> {}
        }
    }
}

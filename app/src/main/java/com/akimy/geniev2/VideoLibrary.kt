package com.akimy.geniev2

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.text.Collator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class VideoFolder(val key: String, val title: String, val path: String?)

internal data class LibraryVideo(val uri: Uri, val title: String, val durationMs: Long, val folder: VideoFolder)

internal fun videoFolder(volume: String?, relativePath: String?, bucketId: String?, bucketName: String?): VideoFolder {
    val path = relativePath?.trim('/')?.takeUnless(String::isBlank)
    val name = path?.substringAfterLast('/') ?: bucketName?.takeUnless(String::isBlank) ?: "Other videos"
    val location = path?.let { "path/$it" } ?: "bucket/${bucketId ?: bucketName.orEmpty()}"
    return VideoFolder("${volume.orEmpty()}/$location", name, path)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoLibrary(app: GenieApp) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val media by app.media.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var folderKey by rememberSaveable { mutableStateOf<String?>(null) }
    var details by remember { mutableStateOf<LibraryVideo?>(null) }
    var settings by remember { mutableStateOf(false) }
    var libraryMenu by remember { mutableStateOf(false) }
    var external by rememberSaveable { mutableStateOf(false) }
    val preferences = remember(context) { context.getSharedPreferences("video-player", Context.MODE_PRIVATE) }
    var engine by remember {
        val saved = preferences.getString("caption-engine", null)
        mutableStateOf(VideoCaptionEngine.entries.firstOrNull { it.name == saved }
            ?: if (Build.VERSION.SDK_INT >= 33) VideoCaptionEngine.ANDROID else VideoCaptionEngine.VOSK)
    }
    val videos by produceState<List<LibraryVideo>?>(null, refresh) {
        value = withContext(Dispatchers.IO) { readVideos(context) }
    }
    val locations = remember(videos) {
        val collator = Collator.getInstance()
        videos.orEmpty().groupBy { it.folder.key }.values.sortedWith { left, right ->
            val first = left.first().folder
            val second = right.first().folder
            collator.compare(first.title, second.title).takeUnless { it == 0 } ?: first.key.compareTo(second.key)
        }
    }
    val displayCounts = remember(locations) { locations.groupingBy { it.first().folder.title }.eachCount() }
    val folderVideos = locations.firstOrNull { it.first().folder.key == folderKey }
    val folder = folderVideos?.firstOrNull()?.folder
    LaunchedEffect(videos, folderKey) {
        if (videos != null && folder == null && folderKey != null) folderKey = null
    }
    BackHandler(folderKey != null) { folderKey = null }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            VideoPlayerActivity.open(context, uri, null, engine, captions = false)
        }
    }
    val hasAccess = remember(refresh) {
        videoPermissions().any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    val libraryScroll = rememberLazyListState()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = if (folder == null) 16.dp else 4.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (folder != null) IconButton(onClick = { folderKey = null },
                modifier = Modifier.semantics { contentDescription = "Back to video folders" }) {
                GenieGlyph(Glyph.NEXT, Modifier.rotate(180f))
            }
            Text(folder?.title ?: "Videos", Modifier.weight(1f).semantics { heading() },
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
            Box {
                IconButton(onClick = { libraryMenu = true }, modifier = Modifier.semantics { contentDescription = "Video library options" }) {
                    GenieGlyph(Glyph.MORE)
                }
                DropdownMenu(expanded = libraryMenu, onDismissRequest = { libraryMenu = false }) {
                    DropdownMenuItem(text = { Text("Open file") }, onClick = {
                        libraryMenu = false
                        open.launch(arrayOf("video/*"))
                    })
                    DropdownMenuItem(text = { Text(if (media.running) "Manage live capture" else "Live over other apps") }, onClick = {
                        libraryMenu = false
                        external = true
                    })
                    DropdownMenuItem(text = { Text("Media settings") }, onClick = { libraryMenu = false; settings = true })
                }
            }
        }
        if (folder == null && (!hasAccess || hasPartialVideoPermission(context))) {
            TextButton(onClick = { grant.launch(videoPermissions()) }, Modifier.padding(start = 12.dp)) {
                Text(if (hasAccess) "Choose more videos" else "Allow video access")
            }
        }
        if (videos == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (locations.isEmpty()) Text(if (hasAccess) "No videos in this library." else "Allow access to list videos from this phone.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
        key(folder?.key) {
            val scroll = if (folder == null) libraryScroll else rememberLazyListState()
            LazyColumn(Modifier.weight(1f), state = scroll, contentPadding = PaddingValues(vertical = 6.dp)) {
                if (folderVideos == null) {
                    items(locations, key = { it.first().folder.key }) { items ->
                        val location = items.first().folder
                        VideoFolderRow(location, items.size, displayCounts[location.title] != 1) { folderKey = location.key }
                    }
                } else items(folderVideos, key = { it.uri.toString() }) { video ->
                    VideoLibraryRow(video, details = { details = video }) { withCaptions ->
                        VideoPlayerActivity.open(context, video.uri, video.title, engine, withCaptions)
                    }
                }
            }
        }
    }
    if (settings) VideoSettings(app, engine, { value ->
        engine = value
        preferences.edit().putString("caption-engine", value.name).apply()
    }) { settings = false }
    if (external) ModalBottomSheet(onDismissRequest = { external = false }) {
        Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) { MediaControls(app) }
    }
    details?.let { video ->
        AlertDialog(onDismissRequest = { details = null }, title = { Text("Video details") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(video.title, style = MaterialTheme.typography.titleMedium)
                Text(video.folder.path ?: video.folder.title)
                if (video.durationMs > 0) Text(videoTime(video.durationMs))
            }
        }, confirmButton = { TextButton(onClick = { details = null }) { Text("Done") } })
    }
}

@Composable
private fun VideoFolderRow(folder: VideoFolder, count: Int, showPath: Boolean, open: () -> Unit) {
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 7.dp).heightIn(min = 42.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
                Box(Modifier.size(50.dp, 38.dp), contentAlignment = Alignment.Center) {
                    GenieGlyph(Glyph.FOLDER, size = 23.dp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(folder.title, style = MaterialTheme.typography.titleMedium)
                val countLabel = if (count == 1) "1 video" else "$count videos"
                Text(if (showPath && folder.path != null) "$countLabel · ${folder.path}" else countLabel,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            GenieGlyph(Glyph.NEXT, size = 17.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    HorizontalDivider(Modifier.padding(start = 78.dp, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
}

@Composable
private fun VideoLibraryRow(video: LibraryVideo, details: () -> Unit, play: (Boolean) -> Unit) {
    val context = LocalContext.current
    val thumbnail by produceState<Bitmap?>(null, video.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(video.uri, Size(192, 108), null) }.getOrNull()
        }
    }
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(onClick = { play(false) }, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.background) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceVariant) {
                    Box(Modifier.size(96.dp, 54.dp), contentAlignment = Alignment.Center) {
                        val image = thumbnail
                        if (image != null) Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else GenieGlyph(Glyph.CAPTIONS)
                        if (video.durationMs > 0) Text(videoTime(video.durationMs),
                            Modifier.align(Alignment.BottomEnd).padding(4.dp)
                                .background(Color.Black.copy(alpha = .72f), MaterialTheme.shapes.extraSmall)
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                            color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
                Text(video.title, modifier = Modifier.weight(1f), maxLines = 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            }
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.semantics { contentDescription = "Options for ${video.title}" }) {
                GenieGlyph(Glyph.MORE, size = 20.dp)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Play with captions") }, onClick = { menu = false; play(true) })
                DropdownMenuItem(text = { Text("Video details") }, onClick = { menu = false; details() })
            }
        }
    }
    HorizontalDivider(Modifier.padding(start = 124.dp, end = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
}

private fun videoPermissions() = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun hasPartialVideoPermission(context: Context) = Build.VERSION.SDK_INT >= 34 &&
    context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED &&
    context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED

private fun readVideos(context: Context): List<LibraryVideo> = try {
    val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    val columns = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION,
        MediaStore.Video.Media.VOLUME_NAME, MediaStore.Video.Media.RELATIVE_PATH, MediaStore.Video.Media.BUCKET_ID,
        MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
    context.contentResolver.query(collection, columns, null, null, "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val volume = cursor.getString(3)
                val media = volume?.let(MediaStore.Video.Media::getContentUri) ?: collection
                add(LibraryVideo(ContentUris.withAppendedId(media, cursor.getLong(0)), cursor.getString(1) ?: "Video",
                    cursor.getLong(2), videoFolder(volume, cursor.getString(4), cursor.getString(5), cursor.getString(6))))
            }
        }
    }.orEmpty()
} catch (_: SecurityException) { emptyList() }

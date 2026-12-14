package com.thuyav.artist

import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFFFD23D),
                    onPrimary = Color(0xFF111111),
                    secondary = Color(0xFFFF3D7F),
                    background = Color(0xFF101010),
                    surface = Color(0xFF1A1A1A),
                ),
            ) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    EditorScreen()
                }
            }
        }
    }
}

@Composable
fun EditorScreen(vm: EditorViewModel = viewModel()) {
    val songPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.setSong(uri)
    }
    val bgPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        vm.addBackgrounds(uris)
    }
    val charPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        vm.addCharacters(uris)
    }
    val imagesOnly = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    val busy = vm.exporting

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Thuyav Artist", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        // Preview
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = { ctx -> PreviewView(ctx).apply { timeSource = { vm.currentTime() } } },
                modifier = Modifier
                    .height(380.dp)
                    .aspectRatio(9f / 16f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
                update = { v ->
                    v.scene = vm.scene()
                    v.playing = vm.playing
                    v.invalidate()
                },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Button(onClick = vm::togglePlay, enabled = vm.songUri != null && !busy) {
                Text(if (vm.playing) "Pause" else "Play")
            }
        }

        // 1. Song
        Section("1. Song") {
            OutlinedButton(onClick = { songPicker.launch(arrayOf("audio/*")) }, enabled = !busy) {
                Text(if (vm.songUri == null) "Song select" else "Song maathu")
            }
            if (vm.songName.isNotEmpty()) Text(vm.songName, fontWeight = FontWeight.SemiBold)
            if (vm.songStatus.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (vm.analyzing) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(vm.songStatus, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                }
            }
        }

        // 2. Background images
        Section("2. Background images") {
            OutlinedButton(onClick = { bgPicker.launch(imagesOnly) }, enabled = !busy) { Text("Images add pannu") }
            if (vm.backgrounds.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    vm.backgrounds.forEachIndexed { i, item ->
                        ThumbCard(
                            bitmap = item.bitmap,
                            number = i + 1,
                            canLeft = i > 0,
                            canRight = i < vm.backgrounds.size - 1,
                            enabled = !busy,
                            onLeft = { vm.moveBackground(i, -1) },
                            onRight = { vm.moveBackground(i, 1) },
                            onRemove = { vm.removeBackground(i) },
                        )
                    }
                }
            }
        }

        // 3. Characters
        Section("3. Characters") {
            OutlinedButton(onClick = { charPicker.launch(imagesOnly) }, enabled = !busy) { Text("Character photos add pannu") }
            vm.characters.forEachIndexed { i, item ->
                CharacterRow(
                    item = item,
                    number = i + 1,
                    canUp = i > 0,
                    canDown = i < vm.characters.size - 1,
                    enabled = !busy,
                    onMove = { vm.setMove(i, it) },
                    onUp = { vm.moveCharacter(i, -1) },
                    onDown = { vm.moveCharacter(i, 1) },
                    onRemove = { vm.removeCharacter(i) },
                )
            }
        }

        // 4. Effects
        Section("4. Effects") {
            SwitchRow("Zoom", vm.zoomOn, !busy) { vm.zoomOn = it }
            SwitchRow("Shake", vm.shakeOn, !busy) { vm.shakeOn = it }
            SwitchRow("Dance", vm.danceOn, !busy) { vm.danceOn = it }
        }

        // 5. Save
        Section("5. Save") {
            Button(onClick = vm::export, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("Save MP4")
            }
            if (busy) {
                LinearProgressIndicator(progress = { vm.exportProgress }, modifier = Modifier.fillMaxWidth())
                Text("${(vm.exportProgress * 100).toInt()}%")
            }
            if (vm.message.isNotEmpty()) Text(vm.message)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun ThumbCard(
    bitmap: Bitmap,
    number: Int,
    canLeft: Boolean,
    canRight: Boolean,
    enabled: Boolean,
    onLeft: () -> Unit,
    onRight: () -> Unit,
    onRemove: () -> Unit,
) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(width = 84.dp, height = 140.dp)
                    .clip(RoundedCornerShape(8.dp)),
            )
            Text(
                "$number",
                modifier = Modifier
                    .padding(4.dp)
                    .background(Color(0xAA000000), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp),
            )
        }
        Row {
            TextButton(onClick = onLeft, enabled = enabled && canLeft) { Text("◀") }
            TextButton(onClick = onRight, enabled = enabled && canRight) { Text("▶") }
        }
        TextButton(onClick = onRemove, enabled = enabled) { Text("✕ Remove") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CharacterRow(
    item: CharItem,
    number: Int,
    canUp: Boolean,
    canDown: Boolean,
    enabled: Boolean,
    onMove: (Move) -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(width = 72.dp, height = 96.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF333333)),
            contentAlignment = Alignment.Center,
        ) {
            val sticker = item.sticker
            when {
                sticker != null -> {
                    val image = remember(sticker) { sticker.asImageBitmap() }
                    Image(bitmap = image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
                item.failed -> Text("Fail", color = Color(0xFFFF6B6B))
                else -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("Character $number", fontWeight = FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Move.entries.forEach { mv ->
                    FilterChip(
                        selected = item.move == mv,
                        onClick = { onMove(mv) },
                        label = { Text(mv.label) },
                        enabled = enabled,
                    )
                }
            }
            Row {
                TextButton(onClick = onUp, enabled = enabled && canUp) { Text("◀") }
                TextButton(onClick = onDown, enabled = enabled && canDown) { Text("▶") }
                TextButton(onClick = onRemove, enabled = enabled) { Text("✕ Remove") }
            }
        }
    }
}

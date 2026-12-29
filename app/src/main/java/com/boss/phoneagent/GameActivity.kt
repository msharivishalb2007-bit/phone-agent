package com.boss.phoneagent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.random.Random

// Simple runner game + AI agent mode.
// Neenga velayadalam (tap = jump), illa "Agent velayadattum" ON panna
// agent-e obstacle paathu correct time-la jump pannum.
// Idhu dhaan game agent oda first step: screen state padichu action edukkuradhu.
class GameActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Sample jump game DISABLED: it kept opening over real games
        // when the user said "game" (reported bug). Never launch it.
        finish()
    }
}

@Composable
fun RunnerGame() {
    var playerY by remember { mutableFloatStateOf(0f) }      // 0 = ground
    var velocity by remember { mutableFloatStateOf(0f) }
    var obstacleX by remember { mutableFloatStateOf(1.2f) }  // 1.2 = screen veliya
    var score by remember { mutableIntStateOf(0) }
    var gameOver by remember { mutableStateOf(false) }
    var agentMode by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(0.012f) }

    fun jump() {
        if (playerY == 0f && !gameOver) velocity = 0.045f
    }

    fun reset() {
        playerY = 0f; velocity = 0f; obstacleX = 1.2f
        score = 0; gameOver = false; speed = 0.012f
    }

    // Game loop: ovvoru frame-um world update aagum
    LaunchedEffect(gameOver) {
        while (!gameOver) {
            delay(16) // ~60 fps

            // Player physics: jump + gravity
            if (velocity != 0f || playerY > 0f) {
                playerY += velocity
                velocity -= 0.0035f
                if (playerY <= 0f) { playerY = 0f; velocity = 0f }
            }

            // Obstacle move aagum
            obstacleX -= speed
            if (obstacleX < -0.1f) {
                obstacleX = 1f + Random.nextFloat() * 0.5f
                score++
                speed += 0.0006f // konjam konjama speed jaasthi
            }

            // AGENT BRAIN: obstacle kitta varum podhu, player ground-la
            // irundha jump pannu. Idhu dhaan simple game AI.
            if (agentMode && obstacleX in 0.22f..0.30f && playerY == 0f) {
                jump()
            }

            // Collision: obstacle player idathula, player keezha irundha game over
            if (obstacleX in 0.12f..0.20f && playerY < 0.12f) {
                gameOver = true
            }
        }
    }

    MaterialTheme {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Text("Runner Game  •  Score: $score",
                style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Agent velayadattum")
                Switch(checked = agentMode, onCheckedChange = { agentMode = it })
                Spacer(Modifier.width(16.dp))
                if (gameOver) Button(onClick = { reset() }) { Text("Marupadiyum") }
            }
            if (gameOver) Text("Game Over! Score: $score",
                color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(16.dp))

            Canvas(
                Modifier.fillMaxWidth().weight(1f)
                    .pointerInput(Unit) { detectTapGestures { jump() } }
            ) {
                val groundY = size.height * 0.85f
                // Ground
                drawRect(Color(0xFF8D6E63),
                    topLeft = Offset(0f, groundY),
                    size = Size(size.width, size.height - groundY))
                // Player (red car box)
                val px = size.width * 0.15f
                val py = groundY - 60f - playerY * size.height
                drawRect(Color.Red, topLeft = Offset(px, py), size = Size(70f, 60f))
                // Obstacle (barrel)
                val ox = obstacleX * size.width
                drawRect(Color(0xFF5D4037),
                    topLeft = Offset(ox, groundY - 70f), size = Size(50f, 70f))
            }
            Text("Tap = jump. Agent mode ON panna agent-e velayadum.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

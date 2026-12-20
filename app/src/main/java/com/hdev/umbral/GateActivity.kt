package com.hdev.umbral

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.lifecycleScope
import com.hdev.umbral.ui.theme.UmbralAmber
import com.hdev.umbral.ui.theme.UmbralDanger
import com.hdev.umbral.ui.theme.UmbralSurface
import com.hdev.umbral.ui.theme.UmbralText
import com.hdev.umbral.ui.theme.UmbralTextDim
import com.hdev.umbral.ui.theme.UmbralTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ventana que el guardián lanza cuando una app vigilada pasa a primer plano.
 * Es translúcida, no aparece en recientes y no se puede cerrar tocando fuera.
 */
class GateActivity : ComponentActivity() {

    private val target = mutableStateOf<String?>(null)
    private var handled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setFinishOnTouchOutside(false)
        acceptIntent(intent)

        setContent {
            UmbralTheme {
                val pkg = target.value
                if (pkg == null) {
                    LaunchedEffect(Unit) { finish() }
                } else {
                    GateScreen(
                        packageName = pkg,
                        onSearch = ::chooseSearch,
                        onFlee = ::chooseFlee,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptIntent(intent)
    }

    private fun acceptIntent(intent: Intent) {
        val pkg = intent.getStringExtra(EXTRA_TARGET)
        val selected = getSharedPreferences(MainViewModel.PREFS, MODE_PRIVATE)
            .getStringSet(MainViewModel.KEY_TARGETS, emptySet())
            .orEmpty()
        target.value = if (
            pkg != null &&
            pkg != packageName &&
            RootShell.isValidPackage(pkg) &&
            pkg in selected
        ) {
            handled = false
            pkg
        } else {
            null
        }
    }

    /** "A buscar algo": permite que la app vuelva a primer plano sin repetir la pregunta. */
    private fun chooseSearch() {
        if (handled) return
        val pkg = target.value ?: return
        handled = true
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                RootShell.allowTarget(pkg, GRACE_SECONDS)
            }
            if (!ok) {
                Toast.makeText(
                    this@GateActivity,
                    "Umbral necesita root para conceder la gracia",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            finish()
        }
    }

    /** "A huir de algo": cierra la app vigilada y después la ventana. */
    private fun chooseFlee() {
        if (handled) return
        val pkg = target.value ?: return
        handled = true
        lifecycleScope.launch {
            val stopped = withContext(Dispatchers.IO) {
                // Gracia muy corta solo para un posible resume transitorio
                // mientras el force-stop surte efecto.
                RootShell.allowTarget(pkg, FLEE_GRACE_SECONDS)
                RootShell.forceStop(pkg)
            }
            if (!stopped) {
                Toast.makeText(
                    this@GateActivity,
                    "No se pudo cerrar $pkg",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            finish()
        }
    }

    companion object {
        const val EXTRA_TARGET = "com.hdev.umbral.extra.TARGET"

        /** Tiempo de gracia tras elegir "A buscar algo" (el guardián lo consume al instante). */
        private const val GRACE_SECONDS = 8L
        private const val FLEE_GRACE_SECONDS = 2L
    }
}

private data class TargetInfo(val label: String, val icon: ImageBitmap?)

@Composable
private fun GateScreen(
    packageName: String,
    onSearch: () -> Unit,
    onFlee: () -> Unit,
) {
    val context = LocalContext.current
    val info = remember(packageName) {
        runCatching {
            val pm = context.applicationContext.packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            val label = pm.getApplicationLabel(appInfo).toString()
            val icon = runCatching {
                appInfo.loadIcon(pm).toBitmap(width = 96, height = 96).asImageBitmap()
            }.getOrNull()
            TargetInfo(label, icon)
        }.getOrNull()
    }

    BackHandler(enabled = true, onBack = onFlee)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xCC070605), Color(0xF0070605)),
                ),
            )
            .pointerInput(Unit) { detectTapGestures { } }
            .systemBarsPadding()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        GateCard(
            label = info?.label ?: packageName,
            icon = info?.icon,
            onSearch = onSearch,
            onFlee = onFlee,
        )
    }
}

@Composable
private fun GateCard(
    label: String,
    icon: ImageBitmap?,
    onSearch: () -> Unit,
    onFlee: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp),
        shape = RoundedCornerShape(32.dp),
        color = UmbralSurface,
        contentColor = UmbralText,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
        shadowElevation = 24.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Image(
                    bitmap = icon,
                    contentDescription = null,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(16.dp)),
                    contentScale = ContentScale.Crop,
                )
                Spacer(Modifier.height(12.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = UmbralText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(18.dp))
            Text(
                text = stringResource(R.string.gate_overline),
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 4.sp,
                color = UmbralAmber,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.gate_question),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                color = UmbralText,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.gate_subtitle, label),
                style = MaterialTheme.typography.bodyMedium,
                color = UmbralTextDim,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            Button(
                onClick = onSearch,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = UmbralAmber,
                    contentColor = Color(0xFF201504),
                ),
            ) {
                Text(
                    text = stringResource(R.string.gate_search),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = onFlee,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, UmbralDanger.copy(alpha = 0.55f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = UmbralDanger),
            ) {
                Text(
                    text = stringResource(R.string.gate_flee),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF070605)
@Composable
private fun GateCardPreview() {
    UmbralTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            GateCard(
                label = "Aplicación de ejemplo",
                icon = null,
                onSearch = {},
                onFlee = {},
            )
        }
    }
}

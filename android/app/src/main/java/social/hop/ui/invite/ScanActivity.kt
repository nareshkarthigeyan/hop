package social.hop.ui.invite

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import com.google.zxing.BarcodeFormat
import social.hop.ui.components.ButtonStyle
import social.hop.ui.components.HopIcons
import social.hop.ui.components.PillButton
import social.hop.ui.theme.HopTheme
import social.hop.ui.theme.Space
import social.hop.util.rememberHaptics

/** Opens [ScanActivity]; the result is the first QR code's text, or null when the person backed out. */
class HopScanContract : ActivityResultContract<Unit, String?>() {
    override fun createIntent(context: Context, input: Unit) = Intent(context, ScanActivity::class.java)

    override fun parseResult(resultCode: Int, intent: Intent?): String? =
        if (resultCode == Activity.RESULT_OK) intent?.getStringExtra(ScanActivity.EXTRA_CONTENTS) else null
}

/**
 * Hop's invite scanner: the camera fills the screen, a rounded frame marks where to
 * hold the code, and a light toggle helps in the dark. Back or Close returns nothing.
 */
class ScanActivity : ComponentActivity() {
    private var view: DecoratedBarcodeView? = null
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HopTheme {
                ScannerScreen(
                    onView = { view = it },
                    onResult = { text -> finishWith(text) },
                    onClose = { finishWith(null) },
                )
            }
        }
    }

    private fun finishWith(text: String?) {
        if (done) return
        done = true
        if (text == null) setResult(Activity.RESULT_CANCELED)
        else setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_CONTENTS, text))
        finish()
    }

    override fun onResume() {
        super.onResume()
        view?.resume()
    }

    override fun onPause() {
        view?.pause()
        super.onPause()
    }

    companion object {
        const val EXTRA_CONTENTS = "contents"
    }
}

@Composable
private fun ScannerScreen(onView: (DecoratedBarcodeView) -> Unit, onResult: (String) -> Unit, onClose: () -> Unit) {
    val haptics = rememberHaptics()
    var torch by remember { mutableStateOf(false) }
    var barcode by remember { mutableStateOf<DecoratedBarcodeView?>(null) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize().testTag("scan-camera"),
            factory = { ctx ->
                DecoratedBarcodeView(ctx).also { v ->
                    // Hop draws its own frame and hint, so hide zxing's.
                    v.viewFinder.visibility = View.GONE
                    v.statusView.visibility = View.GONE
                    v.barcodeView.decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
                    v.decodeContinuous(object : BarcodeCallback {
                        override fun barcodeResult(result: BarcodeResult?) {
                            val text = result?.text ?: return
                            haptics.tick()
                            onResult(text)
                        }
                    })
                    v.resume()
                    barcode = v
                    onView(v)
                }
            },
        )
        Canvas(Modifier.fillMaxSize()) {
            val side = size.minDimension * 0.68f
            val topLeft = Offset((size.width - side) / 2f, (size.height - side) / 2f - size.height * 0.04f)
            val radius = CornerRadius(28.dp.toPx())
            // Dim everything but the frame by drawing four rectangles around it.
            val dim = Color.Black.copy(alpha = 0.55f)
            drawRect(dim, Offset.Zero, Size(size.width, topLeft.y))
            drawRect(dim, Offset(0f, topLeft.y + side), Size(size.width, size.height - topLeft.y - side))
            drawRect(dim, Offset(0f, topLeft.y), Size(topLeft.x, side))
            drawRect(dim, Offset(topLeft.x + side, topLeft.y), Size(size.width - topLeft.x - side, side))
            drawRoundRect(Color.White, topLeft, Size(side, side), radius, style = Stroke(3.dp.toPx()))
        }
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = Space.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth().padding(top = Space.m), horizontalArrangement = Arrangement.End) {
                PillButton("Close", onClose, style = ButtonStyle.Outline, leading = HopIcons.Close, small = true, modifier = Modifier.testTag("scan-close"))
            }
            Spacer(Modifier.weight(1f))
            androidx.compose.material3.Text(
                "Point at a friend's Hop invite code",
                style = HopTheme.type.callout,
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("scan-hint"),
            )
            Spacer(Modifier.height(Space.m))
            PillButton(
                if (torch) "Light off" else "Light on",
                {
                    torch = !torch
                    if (torch) barcode?.setTorchOn() else barcode?.setTorchOff()
                },
                style = ButtonStyle.Outline,
                small = true,
                modifier = Modifier.testTag("scan-torch"),
            )
            Spacer(Modifier.height(Space.xl))
        }
    }
}

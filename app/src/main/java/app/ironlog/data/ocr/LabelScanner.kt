package app.ironlog.data.ocr

import android.content.Context
import android.graphics.Bitmap
import dagger.hilt.android.qualifiers.ApplicationContext
import app.ironlog.domain.calc.ocr.LabelScan
import app.ironlog.domain.calc.ocr.OcrImage
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reads a nutrition label from a photo, on the phone. The models are only in memory while reading. */
@Singleton
class LabelScanner @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun read(photo: Bitmap): LabelScan = withContext(Dispatchers.Default) {
        val pixels = IntArray(photo.width * photo.height)
        photo.getPixels(pixels, 0, photo.width, 0, 0, photo.width, photo.height)
        val chars = asset("chars.txt").toString(Charsets.UTF_8).split("\n")
        TextReader(asset("det.onnx"), asset("rec.onnx"), chars).use { it.label(OcrImage(photo.width, photo.height, pixels)).second }
    }

    private fun asset(name: String): ByteArray = context.assets.open("ocr/$name").use { it.readBytes() }
}

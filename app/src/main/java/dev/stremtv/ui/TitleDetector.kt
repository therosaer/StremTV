package dev.stremtv.ui

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ConcurrentHashMap

/**
 * Tells whether a backdrop already has the title printed on it, so cards add the logo only to textless art.
 * Runs ML Kit's bundled (offline) text recognizer once per image URL and remembers the answer.
 */
object TitleDetector {
    private val results = ConcurrentHashMap<String, Boolean>()
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    fun cached(url: String): Boolean? = results[url]

    /** [onResult] is called on the main thread. A failed scan counts as "no title art" so the logo still shows. */
    fun detect(url: String?, bmp: Bitmap, onResult: (Boolean) -> Unit) {
        if (url == null) return
        results[url]?.let { onResult(it); return }
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { text ->
                // Baked titles are large lettering: any line of 3+ letters at least ~7% of the image tall counts.
                val minHeight = bmp.height * 0.07f
                val titled = text.textBlocks.flatMap { it.lines }.any { line ->
                    line.text.count { it.isLetterOrDigit() } >= 3 && (line.boundingBox?.height() ?: 0) >= minHeight
                }
                results[url] = titled
                onResult(titled)
            }
            .addOnFailureListener { results[url] = false; onResult(false) }
    }
}

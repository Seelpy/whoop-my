package local.wearable.tracker

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

internal class LocalSpeech(context: Context, private val event: (List<String>?, Boolean) -> Unit) {
    private val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
    init {
        engine.setRecognitionListener(object : RecognitionListener {
            override fun onResults(values: Bundle) =
                event(values.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty(), true)
            override fun onPartialResults(values: Bundle) =
                event(values.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty(), false)
            override fun onError(error: Int) = event(null, true)
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
    }

    fun start() = engine.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true))

    fun close() { engine.cancel(); engine.destroy() }
}

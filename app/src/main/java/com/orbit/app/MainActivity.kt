package com.orbit.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity(), TextToSpeech.OnInitListener {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var chatText: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private lateinit var modeSpinner: Spinner
    private lateinit var tts: TextToSpeech
    private var speech: SpeechRecognizer? = null
    private var history = JSONArray()

    @Volatile private var gen = 0

    private val modes = listOf("Normal", "Work", "Focus", "Study", "Night", "Game", "Friend")
    private val modePrompts = mapOf(
        "Normal" to "Tum Orbit ho, ek dost jaisa personal assistant.",
        "Work" to "Tum Orbit ho. Kaam par focus karo, seedhe aur professional jawab do.",
        "Focus" to "Tum Orbit ho. Short jawab do, distractions kam karo.",
        "Study" to "Tum Orbit ho, ek teacher ki tarah step by step samjhao.",
        "Night" to "Tum Orbit ho. Dheere aur relaxed andaaz mein baat karo.",
        "Game" to "Tum Orbit ho. Fun aur energetic andaaz mein baat karo.",
        "Friend" to "Tum Orbit ho, ek close dost ki tarah friendly baat karo."
    )

    private fun prefs() = getSharedPreferences("orbit", Context.MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        chatText = findViewById(R.id.chatText)
        scroll = findViewById(R.id.scroll)
        input = findViewById(R.id.input)
        modeSpinner = findViewById(R.id.modeSpinner)

        modeSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, modes)
        tts = TextToSpeech(this, this)

        history = JSONArray(prefs().getString("history", "[]") ?: "[]")
        for (i in 0 until history.length()) {
            val m = history.getJSONObject(i)
            val who = if (m.getString("role") == "user") "Aap" else "Orbit"
            chatText.append("$who: ${m.getString("content")}\n\n")
        }
        if (history.length() == 0) {
            addLine("Orbit", "Namaste! Main Orbit hoon. Settings mein Groq key daalo, phir baat shuru karo.")
        }

        findViewById<Button>(R.id.sendBtn).setOnClickListener { sendMessage() }
        findViewById<Button>(R.id.micBtn).setOnClickListener { askMicPermissionAndListen() }
        findViewById<Button>(R.id.stopBtn).setOnClickListener { emergencyStop() }
        findViewById<Button>(R.id.clearBtn).setOnClickListener { clearChat() }
        findViewById<Button>(R.id.settingsBtn).setOnClickListener { showSettings() }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) tts.language = Locale("en", "IN")
    }

    override fun onDestroy() {
        tts.shutdown()
        speech?.destroy()
        super.onDestroy()
    }

    private fun addLine(who: String, msg: String) {
        chatText.append("$who: $msg\n\n")
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun saveHistory() {
        while (history.length() > 20) history.remove(0)
        prefs().edit().putString("history", history.toString()).apply()
    }

    private fun clearChat() {
        history = JSONArray()
        prefs().edit().remove("history").apply()
        chatText.text = ""
        addLine("Orbit", "Chat clear ho gayi.")
    }

    private fun emergencyStop() {
        gen++
        tts.stop()
        speech?.cancel()
        addLine("Orbit", "Ruk gaya. Aap bolo, main sun raha hoon.")
    }

    private fun sendMessage() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return

        val key = prefs().getString("groq_key", "") ?: ""
        if (key.isEmpty()) {
            showSettings()
            return
        }

        input.setText("")
        addLine("Aap", text)
        history.put(JSONObject().put("role", "user").put("content", text))
        saveHistory()

        val mode = modeSpinner.selectedItem.toString()
        val snapshot = JSONArray(history.toString())
        val myGen = gen

        thread {
            var ok = true
            val reply = try {
                askGroq(key, mode, snapshot)
            } catch (e: Exception) {
                ok = false
                "Error: ${e.message}"
            }
            handler.post {
                if (myGen != gen) return@post
                addLine("Orbit", reply)
                if (ok) {
                    history.put(JSONObject().put("role", "assistant").put("content", reply))
                    saveHistory()
                    tts.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "orbit")
                }
            }
        }
    }

    private fun askGroq(key: String, mode: String, past: JSONArray): String {
        val messages = JSONArray()
        val sys = (modePrompts[mode] ?: modePrompts["Normal"]!!) +
                " Hinglish (Hindi + English, Roman script) mein short aur saaf jawab do."
        messages.put(JSONObject().put("role", "system").put("content", sys))
        for (i in 0 until past.length()) messages.put(past.getJSONObject(i))

        val body = JSONObject()
            .put("model", "llama-3.3-70b-versatile")
            .put("messages", messages)

        val conn = URL("https://api.groq.com/openai/v1/chat/completions").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Authorization", "Bearer $key")
        conn.doOutput = true
        conn.connectTimeout = 15000
        conn.readTimeout = 60000
        conn.outputStream.use { it.write(body.toString().toByteArray()) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val response = stream?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) throw Exception("Groq error ($code): $response")

        return JSONObject(response)
            .getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .getString("content")
    }

    private fun askMicPermissionAndListen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        } else {
            startListening()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startListening()
        }
    }

    private fun startListening() {
        val rec = SpeechRecognizer.createSpeechRecognizer(this)
        speech = rec
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                input.setText(text)
                sendMessage()
            }
            override fun onError(error: Int) {
                addLine("Orbit", "Awaaz samajh nahi aayi, dobara try karo.")
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
        rec.startListening(intent)
    }

    private fun showSettings() {
        val box = EditText(this)
        box.hint = "Groq API key"
        box.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        box.setText(prefs().getString("groq_key", ""))

        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setMessage("Groq API key yahan paste karo")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                prefs().edit().putString("groq_key", box.text.toString().trim()).apply()
                addLine("Orbit", "Key save ho gayi.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

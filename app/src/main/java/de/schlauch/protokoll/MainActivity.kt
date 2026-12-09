package de.schlauch.protokoll

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var langCode = "de"

    private var recordingJob: Job? = null
    @Volatile private var recording = false
    private var audioRecord: AudioRecord? = null
    private val diarizer = Diarizer()
    private val segments = ArrayList<String>()
    private var startMs = 0L

    private var voskModel: Model? = null

    private var engine: Engine? = null
    private var llmName: String? = null

    private lateinit var spinnerLang: Spinner
    private lateinit var btnRecord: Button
    private lateinit var txtStatus: TextView
    private lateinit var txtPartial: TextView
    private lateinit var scrollTranscript: ScrollView
    private lateinit var txtTranscript: TextView
    private lateinit var btnModel: Button
    private lateinit var txtModel: TextView
    private lateinit var btnSummarize: Button
    private lateinit var btnSave: Button
    private lateinit var txtResult: TextView

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startRecording() else setStatus("Mikrofon-Berechtigung fehlt.")
    }

    private val pickModel = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { loadLlm(it) } }

    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.rootLayout)
        val basePad = (12 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(
                basePad + bars.left,
                basePad + bars.top,
                basePad + bars.right,
                basePad + bars.bottom
            )
            insets
        }

        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
        } catch (_: Throwable) {
        }

        spinnerLang = findViewById(R.id.spinnerLang)
        btnRecord = findViewById(R.id.btnRecord)
        txtStatus = findViewById(R.id.txtStatus)
        txtPartial = findViewById(R.id.txtPartial)
        scrollTranscript = findViewById(R.id.scrollTranscript)
        txtTranscript = findViewById(R.id.txtTranscript)
        btnModel = findViewById(R.id.btnModel)
        txtModel = findViewById(R.id.txtModel)
        btnSummarize = findViewById(R.id.btnSummarize)
        btnSave = findViewById(R.id.btnSave)
        txtResult = findViewById(R.id.txtResult)

        val langs = arrayOf("Deutsch (de-DE)", "English (en-US)")
        spinnerLang.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, langs)
        spinnerLang.setSelection(0)
        spinnerLang.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                langCode = if (pos == 0) "de" else "en"
                diarizer.resetAll()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        })

        btnRecord.setOnClickListener {
            if (recording) {
                recording = false
            } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
            ) {
                startRecording()
            } else {
                permLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        btnModel.setOnClickListener { pickModel.launch(arrayOf("*/*")) }
        btnSummarize.setOnClickListener {
            scope.launch { runSummarize() }
        }
        btnSave.setOnClickListener {
            scope.launch { saveMarkdown() }
        }
    }

    private fun setStatus(s: String) = runOnUiThread { txtStatus.text = s }

    private fun startRecording() {
        if (recordingJob?.isActive == true) return
        recordingJob = scope.launch {
            try {
                setStatus("Prüfe Sprachmodell ...")
                val modelPath = withContext(Dispatchers.IO) {
                    ModelInstaller.ensureModel(this@MainActivity, langCode) { pct ->
                        setStatus("Lade Sprachmodell: $pct %")
                    }
                }

                setStatus("Lade Sprachmodell ...")
                val model = withContext(Dispatchers.IO) { Model(modelPath) }
                voskModel = model
                val rec = Recognizer(model, 16000.0f)

                diarizer.resetAll()
                synchronized(segments) { segments.clear() }
                runOnUiThread { txtTranscript.text = ""; txtPartial.text = ""; txtResult.text = "" }
                startMs = System.currentTimeMillis()

                val minBuf = AudioRecord.getMinBufferSize(
                    16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                val bufSize = maxOf(minBuf, 8192) * 2
                val mic = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
                )
                if (mic.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Mikrofon nicht verfügbar")
                }
                audioRecord = mic
                mic.startRecording()
                recording = true
                runOnUiThread { btnRecord.setText(R.string.record_stop) }
                setStatus("Aufnahme läuft ...")

                val shorts = ShortArray(4096)
                while (recording) {
                    val n = mic.read(shorts, 0, shorts.size)
                    if (n <= 0) continue
                    diarizer.consume(shorts, n)
                    val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                    bb.asShortBuffer().put(shorts, 0, n)
                    val bytes = bb.array()
                    if (rec.acceptWaveForm(bytes, n * 2)) {
                        val text = JSONObject(rec.result).optString("text", "").trim()
                        if (text.isNotEmpty()) addSegment(diarizer.snapshot(), text)
                        runOnUiThread { txtPartial.text = "" }
                    } else {
                        val partial = JSONObject(rec.partialResult).optString("partial", "")
                        runOnUiThread { if (txtPartial.text.toString() != partial) txtPartial.text = partial }
                    }
                }

                val tail = JSONObject(rec.finalResult).optString("text", "").trim()
                if (tail.isNotEmpty()) addSegment(diarizer.snapshot(), tail)
            } catch (t: Throwable) {
                setStatus("Fehler: ${t.message}")
            } finally {
                stopAudio()
                runOnUiThread { btnRecord.setText(R.string.record_start) }
                setStatus("Bereit.")
            }
        }
    }

    private fun addSegment(speaker: Int, text: String) {
        val secs = (System.currentTimeMillis() - startMs) / 1000
        val stamp = "%02d:%02d".format(secs / 60, secs % 60)
        val line = "[$stamp] SP$speaker: $text"
        synchronized(segments) { segments.add(line) }
        runOnUiThread {
            txtTranscript.append(line + "\n")
            scrollTranscript.post { scrollTranscript.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun stopAudio() {
        recording = false
        try { audioRecord?.stop() } catch (_: Throwable) {}
        try { audioRecord?.release() } catch (_: Throwable) {}
        audioRecord = null
    }

    private fun loadLlm(uri: Uri) {
        scope.launch {
            try {
                txtModel.text = "Kopiere Modell ..."
                val path = withContext(Dispatchers.IO) { copyModelToStorage(uri) }
                txtModel.text = "Initialisiere Gemma ... (kann 10-30 s dauern)"
                val ok = initEngine(path)
                txtModel.text = if (ok) {
                    "LLM bereit: ${File(path).name}"
                } else {
                    "LLM konnte nicht geladen werden. Einfacher Modus bleibt aktiv."
                }
            } catch (t: Throwable) {
                txtModel.text = "Modell-Fehler: ${t.message}"
            }
        }
    }

    private fun copyModelToStorage(uri: Uri): String {
        val name = queryDisplayName(uri) ?: "model.litertlm"
        val dir = File(filesDir, "llm").apply { mkdirs() }
        val dest = File(dir, name)
        if (dest.exists() && dest.length() > 0) return dest.absolutePath
        contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { input.copyTo(it) }
        } ?: throw IllegalStateException("Datei nicht lesbar")
        return dest.absolutePath
    }

    private fun queryDisplayName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) return c.getString(idx)
        }
        return null
    }

    private suspend fun initEngine(path: String): Boolean = withContext(Dispatchers.IO) {
        try { engine?.close() } catch (_: Throwable) {}
        engine = null
        llmName = null
        val configs = listOf(
            EngineConfig(
                modelPath = path,
                backend = Backend.GPU(),
                cacheDir = cacheDir.absolutePath,
            ),
            EngineConfig(
                modelPath = path,
                cacheDir = cacheDir.absolutePath,
            ),
        )
        var lastErr: String? = null
        for (cfg in configs) {
            try {
                val e = Engine(cfg)
                e.initialize()
                engine = e
                llmName = File(path).name
                return@withContext true
            } catch (t: Throwable) {
                lastErr = t.message
            }
        }
        setStatus("LLM-Fehler: $lastErr")
        false
    }

    private suspend fun runSummarize() = withContext(Dispatchers.Main) {
        val transcript = synchronized(segments) { segments.joinToString("\n") }
        if (transcript.isBlank()) {
            txtResult.text = "Noch kein Text. Erst eine Aufnahme machen."
            return@withContext
        }
        txtResult.text = "Arbeite ..."
        val e = engine
        val out = if (e != null) {
            try {
                withContext(Dispatchers.IO) { Summarizer.withLlm(e, transcript, langCode) }
            } catch (t: Throwable) {
                "KI-Zusammenfassung fehlgeschlagen (${t.message}).\n\n" +
                    Summarizer.extractive(transcript, langCode)
            }
        } else {
            Summarizer.extractive(transcript, langCode)
        }
        txtResult.text = out
    }

    private suspend fun saveMarkdown() = withContext(Dispatchers.IO) {
        try {
            val transcript = synchronized(segments) { segments.joinToString("\n") }
            val summary = withContext(Dispatchers.Main) { txtResult.text.toString() }
            val sdf = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.getDefault())
            val stamp = sdf.format(Date())
            val fname = "protokoll_$stamp.md"
            val md = buildString {
                append("# Protokoll $stamp\n\n")
                append("Sprache: $langCode\n\n## Transkript\n\n")
                if (transcript.isBlank()) append("_leer_\n") else append(transcript).append("\n\n")
                append("## Zusammenfassung & Aufgaben\n\n")
                if (summary.isBlank() || summary == "Arbeite ...") append("_noch nicht erstellt_\n")
                else append(summary).append("\n")
            }
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fname)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/markdown")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Protokoll")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: throw IllegalStateException("Speichern fehlgeschlagen")
            contentResolver.openOutputStream(uri)?.use { it.write(md.toByteArray(Charsets.UTF_8)) }
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, "Gespeichert: Download/Protokoll/$fname", Toast.LENGTH_LONG).show()
            }
        } catch (t: Throwable) {
            setStatus("Speicher-Fehler: ${t.message}")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAudio()
        try { engine?.close() } catch (_: Throwable) {}
        engine = null
        scope.cancel()
    }
}

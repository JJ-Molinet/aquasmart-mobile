package cl.inacap.ti3042.aquasmart

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Monitor por WiFi para el Arduino UNO R4 WiFi (que trae ESP32-S3 con WiFi).
 *
 * El Arduino crea un Access Point "AquaSmartAP" y sirve un server HTTP:
 *   GET  /status        → JSON {led, bomba, temperatura, humedad_suelo, sensor}
 *   GET  /cmd?value=X   → comandos: LED_ON / LED_OFF / PUMP_ON / PUMP_OFF / THR=n
 *
 * Cabecera de demo: cumple lo mismo que el canal Bluetooth (conectar + prender
 * LED), pero por WiFi — necesario si en la clase se usa el R4 WiFi sin HC-05.
 */
class WifiArduinoActivity : AppCompatActivity() {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var ip = "192.168.4.1"
    private val db by lazy { DbHelper(this) }
    private var autoThr = 30.0   // umbral local mostrado en la app (THR=n al sketch)
    private var pollActivo = false
    private var pollJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_wifi_arduino)

        findViewById<Button>(R.id.btnWiFiConnect).setOnClickListener {
            ip = findViewById<TextView>(R.id.etIp).text.toString().trim()
            pedirEstado()
        }
        findViewById<Button>(R.id.btnLedOnWiFi).setOnClickListener { comandar("LED_ON") }
        findViewById<Button>(R.id.btnLedOffWiFi).setOnClickListener { comandar("LED_OFF") }
        findViewById<Button>(R.id.btnLed2OnWiFi).setOnClickListener { comandar("LED2_ON") }
        findViewById<Button>(R.id.btnLed2OffWiFi).setOnClickListener { comandar("LED2_OFF") }
        findViewById<Button>(R.id.btnPumpOnWiFi).setOnClickListener { comandar("PUMP_ON") }
        findViewById<Button>(R.id.btnPumpOffWiFi).setOnClickListener { comandar("PUMP_OFF") }
        findViewById<Button>(R.id.btnAutoOnWiFi).setOnClickListener { comandar("AUTO_ON") }
        findViewById<Button>(R.id.btnAutoOffWiFi).setOnClickListener { comandar("AUTO_OFF") }
        findViewById<Button>(R.id.btnThrUpWiFi).setOnClickListener {
            autoThr = (autoThr + 5.0).coerceAtMost(100.0)
            comandar("THR=${autoThr.toInt()}")
        }
        findViewById<Button>(R.id.btnThrDownWiFi).setOnClickListener {
            autoThr = (autoThr - 5.0).coerceAtLeast(0.0)
            comandar("THR=${autoThr.toInt()}")
        }
        findViewById<Button>(R.id.btnHistWiFi).setOnClickListener { mostrarHistorial() }
        findViewById<Button>(R.id.btnAutoPollWiFi).setOnClickListener {
            pollActivo = !pollActivo
            if (pollActivo) iniciarPoll() else detenerPoll()
        }

        log("💡 Conecta el teléfono al AP del Arduino (AquaSmartAP) y toca «Conectar».")
        log("(snip) Ruta del sketch: arduino/AquaSketch_R4_WiFi.ino en el repo.")
    }

    private fun pedirEstado() {
        log("🌐 Consultando http://$ip/status …")
        scope.launch {
            try {
                val json = httpGet("http://$ip/status")
                val o = JSONObject(json)
                val t = o.optDouble("T", 0.0)
                val hs = o.optDouble("HS", 0.0)
                val ha = o.optDouble("U", 0.0)
                val bomba = o.optBoolean("bomba", false)
                val thrPlaca = o.optInt("thr", autoThr.toInt()).toDouble()
                val estado =
                    "💡 LED=${if (o.optBoolean("LED", false)) "ON" else "off"}   " +
                        "💡💡 LED2=${if (o.optBoolean("LED2", false)) "ON" else "off"}   " +
                        "🚿 bomba=${if (bomba) "ON" else "off"}   " +
                        "🤖 auto=${if (o.optBoolean("auto", false)) "ON" else "off"} (THR=$thrPlaca%)\n" +
                        "🌡️ T=$t°C 🌱 HS=$hs% 💧 HA=$ha% (sensor: ${o.optString("sensor", "—")})"
                // almacenamiento de datos de sensores en SQLite (misma tabla
                // lecturas del modo Bluetooth → historial unificado)
                db.insertLectura(
                    Lectura(
                        ts = System.currentTimeMillis(),
                        temperatura = t,
                        humedadAire = ha,
                        humedadSuelo = hs,
                        bomba = bomba,
                        umbral = thrPlaca,
                        dispositivo = "R4WiFi@$ip"
                    )
                )
                val n = db.latestLecturas(1_000_000).size
                conUI {
                    findViewById<TextView>(R.id.tvEstadoArduino).text = estado
                    log("✅ Estado recibido y 💾 guardado en SQLite (lectura #$n).")
                }
            } catch (e: Exception) {
                conUI { log("❌ No se pudo conectar a http://$ip — ${e.message}") }
            }
        }
    }

    /** Refresca /status cada 5 s para acumular lecturas en el historial. */
    private fun iniciarPoll() {
        pollActivo = true
        pollJob = scope.launch {
            while (isActive && pollActivo) {
                try {
                    val json = httpGet("http://$ip/status")
                    val o = JSONObject(json)
                    val t = o.optDouble("T", 0.0)
                    val hs = o.optDouble("HS", 0.0)
                    val ha = o.optDouble("U", 0.0)
                    val bomba = o.optBoolean("bomba", false)
                    val thrPlaca = o.optInt("thr", autoThr.toInt()).toDouble()
                    db.insertLectura(
                        Lectura(
                            ts = System.currentTimeMillis(),
                            temperatura = t,
                            humedadAire = ha,
                            humedadSuelo = hs,
                            bomba = bomba,
                            umbral = thrPlaca,
                            dispositivo = "R4WiFi@$ip"
                        )
                    )
                    conUI {
                        findViewById<TextView>(R.id.tvEstadoArduino).text =
                            "💡 LED=${if (o.optBoolean("LED", false)) "ON" else "off"}   " +
                                "💡💡 LED2=${if (o.optBoolean("LED2", false)) "ON" else "off"}   " +
                                "🚿 bomba=${if (bomba) "ON" else "off"}   " +
                                "🤖 auto=${if (o.optBoolean("auto", false)) "ON" else "off"} (THR=$thrPlaca%)\n" +
                                "🌡️ T=$t°C 🌱 HS=$hs% 💧 HA=$ha% (sensor: ${o.optString("sensor", "—")})"
                        log("🔄 auto-poll: 💾 HS=$hs% → SQLite (${if (bomba) "bomba ON" else "bomba off"})")
                    }
                } catch (e: Exception) {
                    conUI { log("❌ auto-poll falló: ${e.message}") }
                }
                delay(5000)
            }
        }
        conUI { log("🔄 Auto-poll cada 5 s ACTIVADO — cada lectura se guarda en SQLite.") }
    }

    private fun detenerPoll() {
        pollJob?.cancel()
        pollJob = null
        conUI { log("⏸️ Auto-poll detenido.") }
    }

    private fun mostrarHistorial() {
        val fila = db.latestLecturas(50)
        if (fila.isEmpty()) {
            android.widget.Toast.makeText(this, "Sin lecturas guardadas todavía.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val deWiFi = fila.filter { it.dispositivo.startsWith("R4WiFi") }
        val texto = deWiFi.ifEmpty { fila }.joinToString("\n") { l ->
            val fecha = java.text.SimpleDateFormat("dd-MM HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date(l.ts))
            "$fecha   T=${l.temperatura}°C  HS=${l.humedadSuelo}%  bomba=${if (l.bomba) "ON" else "off"}  (${l.dispositivo})"
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Historial de ${if (deWiFi.isEmpty()) fila.size else deWiFi.size} lecturas (SQLite)")
            .setMessage(texto)
            .setPositiveButton("Cerrar", null)
            .show()
    }

    private fun comandar(cmd: String) {
        log("➡️ /cmd?value=$cmd …")
        scope.launch {
            try {
                val resp = httpGet("http://$ip/cmd?value=$cmd")
                conUI { log("💬 Arduino respondió: ${resp.trim()}") }
                pedirEstado()
            } catch (e: Exception) {
                conUI { log("❌ Error enviando $cmd: ${e.message}") }
            }
        }
    }

    private fun httpGet(url: String): String {
        val conn = (URL(url).openConnection()) as HttpURLConnection
        conn.connectTimeout = 4000
        conn.readTimeout = 4000
        conn.requestMethod = "GET"
        try {
            val inp = conn.inputStream.bufferedReader().readText()
            return inp
        } finally {
            conn.disconnect()
        }
    }

    private fun log(msg: String) {
        runOnUiThread {
            findViewById<TextView>(R.id.tvWiFiLog).append("$msg\n")
        }
    }

    private fun conUI(b: () -> Unit) {
        runOnUiThread(b)
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}

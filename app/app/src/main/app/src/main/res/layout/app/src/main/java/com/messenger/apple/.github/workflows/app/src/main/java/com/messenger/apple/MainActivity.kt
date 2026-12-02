package com.messenger.apple

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.method.ScrollingMovementMethod
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID

class MainActivity : AppCompatActivity() {

    companion object {
        private val APP_UUID: UUID = UUID.fromString("8e1f4a3c-2b9d-4c7e-a513-6f0d9b2e8c41")
        private const val SERVICE_NAME = "AppleGramBT"
        private const val REQ_PERM = 101
    }

    private lateinit var log: TextView
    private lateinit var input: EditText

    private var adapter: BluetoothAdapter? = null
    private var serverThread: ServerThread? = null
    private var clientThread: ClientThread? = null
    private var out: OutputStream? = null
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        log = findViewById(R.id.log)
        input = findViewById(R.id.input)
        log.movementMethod = ScrollingMovementMethod()

        adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null) {
            append("Bluetooth не поддерживается этим устройством.")
        } else if (!adapter!!.isEnabled) {
            append("Bluetooth выключен. Включите его в настройках и вернитесь.")
        }

        askPermissions()

        findViewById<Button>(R.id.btnHost).setOnClickListener { host() }
        findViewById<Button>(R.id.btnConnect).setOnClickListener { pickDevice() }
        findViewById<Button>(R.id.btnSend).setOnClickListener { send() }
        findViewById<Button>(R.id.btnFile).setOnClickListener { sendFile() }
    }

    private fun askPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ActivityCompat.requestPermissions(this,
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT,
                        Manifest.permission.BLUETOOTH_SCAN,
                        Manifest.permission.READ_EXTERNAL_STORAGE), REQ_PERM)
        } else {
            ActivityCompat.requestPermissions(this,
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), REQ_PERM)
        }
    }

    @SuppressLint("MissingPermission")
    private fun host() {
        val a = adapter ?: return
      if (!a.isEnabled) { append("Сначала включите Bluetooth."); return }
        try { a.name = "AppleGram" } catch (_: SecurityException) {}
        closeAll()
        append("Ждём подключения...")
        serverThread = ServerThread(a).also { it.start() }
    }

    private inner class ServerThread(private val a: BluetoothAdapter) : Thread() {
        private var serverSocket: BluetoothServerSocket? = null

        @SuppressLint("MissingPermission")
        override fun run() {
            try {
                serverSocket = a.listenUsingRfcommWithServiceRecord(SERVICE_NAME, APP_UUID)
                while (true) {
                    val socket = try { serverSocket?.accept() }
                        catch (e: IOException) { append("Сервер остановлен."); break } ?: break
                    append("Подключился: ${safeName(socket.remoteDevice)}")
                    startReader(socket)
                    out = socket.outputStream
                    break
                }
            } catch (e: SecurityException) {
                append("Нет разрешения Bluetooth.")
            } catch (e: IOException) {
                append("Ошибка сервера: ${e.message}")
            } finally {
                try { serverSocket?.close() } catch (_: IOException) {}
            }
        }

        fun cancel() { try { serverSocket?.close() } catch (_: IOException) {} }
    }

    @SuppressLint("MissingPermission")
    private fun pickDevice() {
        val a = adapter ?: return
        if (!a.isEnabled) { append("Сначала включите Bluetooth."); return }
        val bonded = try { a.bondedDevices.toList() }
            catch (e: SecurityException) { append("Нет разрешения Bluetooth."); return }
        if (bonded.isEmpty()) {
            append("Нет сопряжённых устройств. Сопрягите телефоны в настройках Bluetooth и повторите.")
            return
        }
        val names = bonded.map { "${safeName(it)} — ${it.address}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Выберите телефон-сервер")
            .setItems(names) { _, which -> connect(bonded[which]) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun connect(device: BluetoothDevice) {
        closeAll()
        append("Подключаемся к ${safeName(device)}...")
        clientThread = ClientThread(device).also { it.start() }
    }

    private inner class ClientThread(private val device: BluetoothDevice) : Thread() {
        private var socket: BluetoothSocket? = null

        @SuppressLint("MissingPermission")
        override fun run() {
            try {
                try {
                    socket = device.createRfcommSocketToServiceRecord(APP_UUID)
                    socket?.connect()
                } catch (e: IOException) {
                    try { socket?.close() } catch (_: IOException) {}
                    val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    socket = (m.invoke(device, 1) as BluetoothSocket)
                    socket?.connect()
                }
                append("Соединение установлено.")
                startReader(socket!!)
                out = socket!!.outputStream
            } catch (e: SecurityException) {
                append("Нет разрешения Bluetooth.")
            } catch (e: Exception) {
                append("Не удалось подключиться: ${e.message ?: e.javaClass.simpleName}")
            }
        }

        fun cancel() { try { socket?.close() } catch (_: IOException) {} }
    }

    private fun startReader(socket: BluetoothSocket) {
        Thread {
            val remote = safeName(socket.remoteDevice)
            try {
              val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("FILE:")) {
                        val parts = line.removePrefix("FILE:").split(":", limit = 2)
                        val name = parts.getOrElse(0) { "file.bin" }
                        val size = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                        val saved = FileReceiver.receive(this@MainActivity, socket.inputStream, name, size)
                        append("$remote прислал файл: $saved")
                    } else {
                        append("$remote: $line")
                    }
                }
            } catch (e: IOException) {
                append("Связь потеряна.")
            }
        }.apply { isDaemon = true }.start()
    }

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        val stream = out ?: run { append("Нет соединения."); return }
        try {
            stream.write((text + "\n").toByteArray(Charsets.UTF_8))
            stream.flush()
            append("Вы: $text")
            input.setText("")
        } catch (e: IOException) {
            append("Не отправлено: ${e.message}")
        }
    }

    private fun sendFile() {
        if (out == null) { append("Нет соединения."); return }
        val intent = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
        }
        filePicker.launch(intent)
    }

    private val filePicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data ?: return@registerForActivityResult
        val stream = out ?: return@registerForActivityResult
        Thread {
            try {
                val name = queryName(uri)
                val size = contentResolver.openInputStream(uri)?.use { it.available().toLong() } ?: 0L
                stream.write("FILE:$name:$size\n".toByteArray(Charsets.UTF_8))
                stream.flush()
                contentResolver.openInputStream(uri)?.use { input ->
                    val buf = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        stream.write(buf, 0, n)
                        total += n
                    }
                    stream.flush()
                    append("Файл отправлен: $name ($total байт)")
                }
            } catch (e: IOException) {
                append("Ошибка отправки файла: ${e.message}")
            }
        }.apply { isDaemon = true }.start()
    }

    private fun queryName(uri: android.net.Uri): String {
        var name = "file.bin"
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
        }
        return name
    }

    private fun append(line: String) { ui.post { log.append("\n$line") } }

    @SuppressLint("MissingPermission")
    private fun safeName(d: BluetoothDevice): String = try {
        d.name ?: d.address
    } catch (e: SecurityException) { d.address }

    private fun closeAll() {
        serverThread?.cancel()
        clientThread?.cancel()
        try { out?.close() } catch (_: IOException) {}
        out = null
    }

    override fun onDestroy() { super.onDestroy(); closeAll() }
}

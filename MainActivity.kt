package com.keypad.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class K(val mod: Int, val code: Int)

class Btn(var key: String, var fx: Float, var fy: Float, var size: Int)

val KEYS: LinkedHashMap<String, K> = LinkedHashMap<String, K>().apply {
    for (i in 0 until 26) put(('A' + i).toString(), K(0, 0x04 + i))
    for (i in 1..9) put(i.toString(), K(0, 0x1D + i))
    put("0", K(0, 0x27))
    put("Space", K(0, 0x2C))
    put("Enter", K(0, 0x28))
    put("Esc", K(0, 0x29))
    put("Tab", K(0, 0x2B))
    put("Backspace", K(0, 0x2A))
    put("Shift", K(0x02, 0))
    put("Ctrl", K(0x01, 0))
    put("Alt", K(0x04, 0))
    put("Up", K(0, 0x52))
    put("Down", K(0, 0x51))
    put("Left", K(0, 0x50))
    put("Right", K(0, 0x4F))
    for (i in 1..12) put("F$i", K(0, 0x3A + i - 1))
}

// Standard 8-byte boot keyboard report descriptor
val DESCRIPTOR: ByteArray = intArrayOf(
    0x05, 0x01, 0x09, 0x06, 0xA1, 0x01,
    0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
    0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
    0x95, 0x05, 0x75, 0x01, 0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x91, 0x02,
    0x95, 0x01, 0x75, 0x03, 0x91, 0x01,
    0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,
    0xC0
).map { it.toByte() }.toByteArray()

@SuppressLint("MissingPermission", "ClickableViewAccessibility")
class MainActivity : Activity() {

    private val btns = mutableListOf<Btn>()
    private val views = HashMap<Btn, TextView>()
    private lateinit var pad: FrameLayout
    private lateinit var status: TextView
    private lateinit var modeBtn: Button
    private lateinit var addBtn: Button
    private var editMode = false
    private var hid: BluetoothHidDevice? = null
    private var host: BluetoothDevice? = null
    private val held = mutableListOf<K>()
    private val executor = Executors.newSingleThreadExecutor()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.rgb(18, 18, 24))

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(8), dp(2), dp(8), dp(2))

        val connectBtn = Button(this)
        connectBtn.text = "Connect"
        connectBtn.setOnClickListener { showConnectMenu() }

        modeBtn = Button(this)
        modeBtn.text = "Edit"
        modeBtn.setOnClickListener { setEdit(!editMode) }

        addBtn = Button(this)
        addBtn.text = "+ Key"
        addBtn.visibility = View.GONE
        addBtn.setOnClickListener { pickKey { k -> addButton(Btn(k, 0.45f, 0.4f, 64)) } }

        status = TextView(this)
        status.setTextColor(Color.LTGRAY)
        status.text = "Starting..."
        status.setPadding(dp(10), 0, 0, 0)

        bar.addView(connectBtn)
        bar.addView(modeBtn)
        bar.addView(addBtn)
        bar.addView(status)

        pad = FrameLayout(this)
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(pad, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        load()
        pad.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) layoutAll()
        }
        requestBt()
    }

    // ---------- Buttons on screen ----------

    private fun layoutAll() {
        pad.removeAllViews()
        views.clear()
        for (b in btns) addView(b)
    }

    private fun addButton(b: Btn) {
        btns.add(b)
        save()
        addView(b)
    }

    private fun addView(b: Btn) {
        val tv = TextView(this)
        tv.text = b.key
        tv.gravity = Gravity.CENTER
        tv.setTextColor(Color.WHITE)
        tv.textSize = 16f
        style(tv, false)
        val s = dp(b.size)
        pad.addView(tv, FrameLayout.LayoutParams(s, s))
        tv.x = b.fx * pad.width
        tv.y = b.fy * pad.height
        clamp(tv, s)
        views[b] = tv
        attach(b, tv)
    }

    private fun clamp(v: View, s: Int) {
        val maxX = (pad.width - s).toFloat().coerceAtLeast(0f)
        val maxY = (pad.height - s).toFloat().coerceAtLeast(0f)
        v.x = v.x.coerceIn(0f, maxX)
        v.y = v.y.coerceIn(0f, maxY)
    }

    private fun style(tv: View, pressed: Boolean) {
        val g = GradientDrawable()
        g.cornerRadius = dp(12).toFloat()
        g.setColor(
            if (pressed) Color.rgb(90, 140, 255)
            else if (editMode) Color.rgb(140, 100, 40)
            else Color.rgb(50, 55, 75)
        )
        g.setStroke(dp(2), Color.rgb(120, 125, 150))
        tv.background = g
    }

    private fun attach(b: Btn, tv: TextView) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0f
        var startY = 0f
        var moved = false
        var pressedKey: K? = null

        tv.setOnTouchListener { v, e ->
            if (!editMode) {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        pressedKey = KEYS[b.key]
                        press(pressedKey)
                        style(tv, true)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        release(pressedKey)
                        pressedKey = null
                        style(tv, false)
                    }
                }
            } else {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX
                        downY = e.rawY
                        startX = v.x
                        startY = v.y
                        moved = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX
                        val dy = e.rawY - downY
                        if (!moved && Math.hypot(dx.toDouble(), dy.toDouble()) > slop) moved = true
                        if (moved) {
                            v.x = startX + dx
                            v.y = startY + dy
                            clamp(v, dp(b.size))
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            b.fx = v.x / pad.width
                            b.fy = v.y / pad.height
                            save()
                        } else {
                            editMenu(b)
                        }
                    }
                }
            }
            true
        }
    }

    private fun setEdit(on: Boolean) {
        editMode = on
        releaseAll()
        modeBtn.text = if (on) "Play" else "Edit"
        addBtn.visibility = if (on) View.VISIBLE else View.GONE
        for ((_, tv) in views) style(tv, false)
        if (on) status.text = "Drag keys. Tap a key to change it."
        else status.text = if (host != null) "Connected" else "Not connected"
    }

    private fun pickKey(done: (String) -> Unit) {
        val names = KEYS.keys.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Choose key")
            .setItems(names) { _, i -> done(names[i]) }
            .show()
    }

    private fun editMenu(b: Btn) {
        AlertDialog.Builder(this)
            .setTitle("Key: ${b.key}")
            .setItems(arrayOf("Change key", "Bigger", "Smaller", "Delete")) { _, i ->
                when (i) {
                    0 -> pickKey { k -> b.key = k; save(); layoutAll() }
                    1 -> { b.size = (b.size + 8).coerceAtMost(200); save(); layoutAll() }
                    2 -> { b.size = (b.size - 8).coerceAtLeast(32); save(); layoutAll() }
                    3 -> { btns.remove(b); save(); layoutAll() }
                }
            }
            .show()
    }

    // ---------- Save / load layout ----------

    private fun save() {
        val arr = JSONArray()
        for (b in btns) {
            arr.put(
                JSONObject()
                    .put("k", b.key)
                    .put("x", b.fx.toDouble())
                    .put("y", b.fy.toDouble())
                    .put("s", b.size)
            )
        }
        getSharedPreferences("keypad", MODE_PRIVATE).edit().putString("layout", arr.toString()).apply()
    }

    private fun load() {
        val s = getSharedPreferences("keypad", MODE_PRIVATE).getString("layout", null)
        if (s != null) {
            try {
                val arr = JSONArray(s)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val k = o.getString("k")
                    if (KEYS.containsKey(k)) {
                        btns.add(Btn(k, o.getDouble("x").toFloat(), o.getDouble("y").toFloat(), o.getInt("s")))
                    }
                }
            } catch (e: Exception) {
            }
        }
        if (btns.isEmpty()) {
            btns.add(Btn("W", 0.15f, 0.15f, 64))
            btns.add(Btn("A", 0.05f, 0.45f, 64))
            btns.add(Btn("S", 0.15f, 0.45f, 64))
            btns.add(Btn("D", 0.25f, 0.45f, 64))
            btns.add(Btn("Space", 0.75f, 0.55f, 72))
            btns.add(Btn("Shift", 0.75f, 0.2f, 64))
        }
    }

    // ---------- Keyboard reports ----------

    private fun press(k: K?) {
        if (k == null) return
        held.add(k)
        sendReport()
    }

    private fun release(k: K?) {
        if (k == null) return
        held.remove(k)
        sendReport()
    }

    private fun releaseAll() {
        held.clear()
        sendReport()
    }

    private fun sendReport() {
        val h = hid ?: return
        val d = host ?: return
        val r = ByteArray(8)
        var mod = 0
        var n = 0
        for (k in held) {
            mod = mod or k.mod
            if (k.code != 0 && n < 6) {
                var dup = false
                for (j in 0 until n) if (r[2 + j].toInt() == k.code) dup = true
                if (!dup) {
                    r[2 + n] = k.code.toByte()
                    n++
                }
            }
        }
        r[0] = mod.toByte()
        try {
            h.sendReport(d, 0, r)
        } catch (e: SecurityException) {
        }
    }

    // ---------- Bluetooth ----------

    private fun adapter(): BluetoothAdapter? =
        (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private fun hasPerm(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun requestBt() {
        if (hasPerm()) startHid()
        else requestPermissions(
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE),
            1
        )
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasPerm()) startHid() else status.text = "Bluetooth permission needed"
    }

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            runOnUiThread {
                status.text = if (registered) "Ready. Tap Connect." else "This phone can't be a keyboard"
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            runOnUiThread {
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    host = device
                    status.text = "Connected to ${device?.name ?: "device"}"
                } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    if (device == host) host = null
                    status.text = "Disconnected"
                }
            }
        }
    }

    private fun startHid() {
        val a = adapter()
        if (a == null || !a.isEnabled) {
            status.text = "Turn Bluetooth on, then reopen the app"
            return
        }
        val ok = a.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile != BluetoothProfile.HID_DEVICE) return
                val h = proxy as BluetoothHidDevice
                hid = h
                val sdp = BluetoothHidDeviceAppSdpSettings(
                    "KeyPad", "Custom keybinds", "KeyPad",
                    BluetoothHidDevice.SUBCLASS1_KEYBOARD, DESCRIPTOR
                )
                h.registerApp(sdp, null, null, executor, callback)
            }

            override fun onServiceDisconnected(profile: Int) {
                hid = null
            }
        }, BluetoothProfile.HID_DEVICE)
        if (!ok) status.text = "This phone can't be a keyboard"
    }

    private fun showConnectMenu() {
        AlertDialog.Builder(this)
            .setTitle("Connect to game phone")
            .setMessage(
                "1. Tap 'Make visible'.\n" +
                    "2. On the game phone: Settings > Bluetooth, find this phone and pair.\n" +
                    "3. If it doesn't connect by itself, tap 'Paired phones' and pick the game phone."
            )
            .setPositiveButton("Make visible") { _, _ ->
                val i = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
                startActivity(i)
            }
            .setNeutralButton("Paired phones") { _, _ -> showPaired() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showPaired() {
        val h = hid
        val a = adapter()
        if (h == null || a == null) {
            Toast.makeText(this, "Bluetooth keyboard not ready yet", Toast.LENGTH_SHORT).show()
            return
        }
        val list = a.bondedDevices.toList()
        if (list.isEmpty()) {
            Toast.makeText(this, "No paired devices. Pair first.", Toast.LENGTH_LONG).show()
            return
        }
        val names = list.map { it.name ?: it.address }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Paired devices")
            .setItems(names) { _, i ->
                status.text = "Connecting..."
                h.connect(list[i])
            }
            .show()
    }

    override fun onPause() {
        super.onPause()
        releaseAll()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            hid?.unregisterApp()
        } catch (e: Exception) {
        }
    }
}

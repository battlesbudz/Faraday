package com.battlesbudz.orbital.emulator

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.util.TimeZone

class MainActivity : Activity(), SensorEventListener {
    private val quality = LinkQuality()
    private lateinit var server: LoopbackServer
    private lateinit var pendant: RoundPendantView
    private lateinit var meter: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var mic: AudioRecord? = null
    private var speaker: AudioTrack? = null
    private var gyroZ = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NativeFirmware.start()
        val now = (System.currentTimeMillis() / 1000L).toInt()
        val tz = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
        NativeFirmware.syncClock(now, tz)
        server = LoopbackServer(quality) {}
        server.start()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
        }
        startAudio()
        val sensors = getSystemService(SensorManager::class.java)
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF071018.toInt())
            setPadding(24, 24, 24, 24)
        }
        pendant = RoundPendantView(this)
        root.addView(pendant, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        meter = TextView(this).apply { setTextColor(0xFFE8F7FF.toInt()); textSize = 14f }
        root.addView(meter)
        root.addView(label("Battery"))
        root.addView(slider(100, 87) { NativeFirmware.battery(it) })
        root.addView(label("Link latency"))
        root.addView(slider(300, 60) { quality.latencyMs = it.coerceIn(60, 300) })
        root.addView(label("Jitter"))
        root.addView(slider(80, 0) { quality.jitterMs = it })
        root.addView(label("Packet loss"))
        root.addView(slider(30, 0) { quality.lossPercent = it })
        root.addView(Button(this).apply {
            text = "True size"
            setOnClickListener {
                pendant.trueSize = !pendant.trueSize
                text = if (pendant.trueSize) "Fit screen" else "True size"
            }
        })
        setContentView(root)
        handler.post(object : Runnable {
            override fun run() {
                pendant.refresh()
                meter.text = "Loopback 127.0.0.1:${LoopbackServer.PORT}  ${"%.1f".format(server.throughputKbps())} kbit/s  gap ${server.longestGapMs} ms"
                handler.postDelayed(this, 33)
            }
        })
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            gyroZ = event.values[2] * 57.3f
        } else if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            NativeFirmware.imu(event.values[0] / 9.81f, event.values[1] / 9.81f, event.values[2] / 9.81f, gyroZ)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
        server.stop()
        mic?.release()
        speaker?.release()
        super.onDestroy()
    }

    private fun startAudio() {
        val min = AudioRecord.getMinBufferSize(16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        mic = AudioRecord(MediaRecorder.AudioSource.MIC, 16_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min.coerceAtLeast(1280))
        speaker = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(16_000)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(1280)
            .build()
        speaker?.play()
        mic?.startRecording()
        Thread {
            val pcm = ShortArray(320)
            val play = ShortArray(320)
            while (!isFinishing) {
                val read = mic?.read(pcm, 0, pcm.size) ?: 0
                if (read == 320) {
                    NativeFirmware.encodeMic(pcm)?.let { server.sendMic(it) }
                }
                val samples = NativeFirmware.takeSpeaker(play)
                if (samples > 0) speaker?.write(play, 0, samples)
            }
        }.start()
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(0xFF9AD7EA.toInt())
    }

    private fun slider(max: Int, value: Int, onChange: (Int) -> Unit) = SeekBar(this).apply {
        this.max = max
        progress = value
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = onChange(progress)
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }
}

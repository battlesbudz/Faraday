package com.battlesbudz.orbital.emulator

object NativeFirmware {
    init {
        System.loadLibrary("orbital_firmware")
    }

    external fun start()
    external fun tick()
    external fun copyFrame(out: ShortArray)
    external fun control(payload: ByteArray)
    external fun display(payload: ByteArray)
    external fun speaker(payload: ByteArray)
    external fun takeSpeaker(out: ShortArray): Int
    external fun encodeMic(pcm: ShortArray): ByteArray?
    external fun takeFrame(out: ByteArray): Int
    external fun touch(x: Int, y: Int, pressed: Boolean)
    external fun swipe(dx: Int, dy: Int)
    external fun imu(ax: Float, ay: Float, az: Float, gz: Float)
    external fun battery(percent: Int)
    external fun syncClock(unix: Int, tzMinutes: Int)
    external fun longestGap(): Int
    external fun micBytes(): Int
}

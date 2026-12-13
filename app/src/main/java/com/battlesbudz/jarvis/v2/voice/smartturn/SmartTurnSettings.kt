package com.battlesbudz.jarvis.v2.voice.smartturn

import android.content.Context
import java.io.File

internal object SmartTurnSettings {
    fun store(context: Context) = SmartTurnModelStore(File(context.filesDir, "voice-models/smart-turn-v3.2"))
}

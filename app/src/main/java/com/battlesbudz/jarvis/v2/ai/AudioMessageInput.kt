package com.battlesbudz.jarvis.v2.ai

import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents

/** Gemma 4 expects instruction text before audio within the same native user message. */
internal fun audioMessageContents(prompt: String, audioBytes: ByteArray): Contents {
    require(audioBytes.isNotEmpty()) { "The voice recording is empty." }
    return Contents.of(Content.Text(prompt), Content.AudioBytes(audioBytes))
}

/**
 * Preserves the proven text→audio prefix and appends the frame after it.
 * All three parts then accompany the spoken request in one native user message.
 */
internal fun audioImageMessageContents(prompt: String, audioBytes: ByteArray, imageBytes: ByteArray): Contents {
    require(audioBytes.isNotEmpty()) { "The voice recording is empty." }
    require(imageBytes.isNotEmpty()) { "The image is empty." }
    return Contents.of(Content.Text(prompt), Content.AudioBytes(audioBytes), Content.ImageBytes(imageBytes))
}

/**
 * Preserves the proven text→sealed-audio prefix and appends the frame after it.
 * The sealed payload and its picture then accompany the spoken request in one native user message.
 */
internal fun sealedAudioImageMessageContents(
    prompt: String,
    artifact: Content.SealedAudioEmbeddings,
    imageBytes: ByteArray,
): Contents {
    require(imageBytes.isNotEmpty()) { "The image is empty." }
    return Contents.of(Content.Text(prompt), artifact, Content.ImageBytes(imageBytes))
}

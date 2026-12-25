package com.battlesbudz.jarvis.v2.voice

/** Pure mirror of the native HWCAP_ASIMDDP selection rule, kept testable on the JVM. */
internal fun phononRuntimeName(hasAsimdDotProduct: Boolean): String =
    if (hasAsimdDotProduct) "libphonon.so" else "libphonon-base.so"

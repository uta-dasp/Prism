package com.prism.music.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What Prism submitted to Android. A receiver may decode or convert it again. */
enum class SurroundOutput {
    ORIGINAL, DIRECT_AC3, DIRECT_EAC3, DIRECT_ATMOS, SURROUND_51, UPMIX_51, STEREO_FALLBACK,
}

object SurroundStatus {
    private val _output = MutableStateFlow(SurroundOutput.ORIGINAL)
    val output = _output.asStateFlow()
    internal fun report(output: SurroundOutput) { _output.value = output }
}

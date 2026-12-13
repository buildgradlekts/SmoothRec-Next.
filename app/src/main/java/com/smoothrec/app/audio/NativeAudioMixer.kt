package com.smoothrec.app.audio

import com.smoothrec.app.BuildConfig

/** Optional JNI implementation; the Kotlin mixer remains the default until device benchmarks pass. */
internal object NativeAudioMixer {
    @Volatile
    private var loadAttempted = false
    @Volatile
    private var available = false
    @Volatile
    private var nativePathUsed = false

    fun resetUsage() {
        nativePathUsed = false
    }

    fun wasUsed(): Boolean = nativePathUsed

    fun mix(
        left: ShortArray,
        right: ShortArray,
        leftCount: Int,
        rightCount: Int,
        output: ShortArray,
        count: Int,
    ): Boolean {
        if (count <= 0 || !BuildConfig.NATIVE_AUDIO_MIXER_ENABLED || !loadLibraryIfNeeded()) {
            return false
        }
        val succeeded = try {
            nativeMix(left, right, leftCount, rightCount, output, count)
        } catch (_: LinkageError) {
            available = false
            false
        } catch (_: RuntimeException) {
            available = false
            false
        }
        if (succeeded) nativePathUsed = true
        return succeeded
    }

    private fun loadLibraryIfNeeded(): Boolean {
        if (loadAttempted) return available
        return synchronized(this) {
            if (!loadAttempted) {
                available = try {
                    System.loadLibrary("smoothrec_native")
                    true
                } catch (_: LinkageError) {
                    false
                }
                loadAttempted = true
            }
            available
        }
    }

    private external fun nativeMix(
        left: ShortArray,
        right: ShortArray,
        leftCount: Int,
        rightCount: Int,
        output: ShortArray,
        count: Int,
    ): Boolean
}

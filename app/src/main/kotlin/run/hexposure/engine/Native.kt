package run.hexposure.engine

/** The engine in C++, see native/src/bridge.cpp. Only the engine process loads it. */
object Native {
    interface Target {
        /** Kinds: 0 drawing steps, 1 loading, 2 tiles while decoding. */
        fun onProgress(kind: Int, step: Int, steps: Int, seconds: Float)
        fun onPreview(step: Int, width: Int, height: Int, rgb: ByteArray)
        fun onFrame(index: Int, count: Int, width: Int, height: Int, rgb: ByteArray)
        /** Comes before the frames. Samples lie channel by channel in turn, between -1 and 1. */
        fun onSound(rate: Int, channels: Int, samples: FloatArray)
    }

    const val START = 0
    const val END = 1
    const val REFERENCE = 2
    const val MASK = 3

    /** Must be the first call: the driver of the AI processor reads these variables only once. */
    @JvmStatic external fun start(variables: Array<ByteArray>)
    @JvmStatic external fun devices(): String
    @JvmStatic external fun version(): String
    /** How hard the AI processor may work from its next step on: 1 cool, 2 steady, 3 fast, 4 the highest clock. */
    @JvmStatic external fun power(level: Int)
    /** Holds the work before its next step, until it is called with false. */
    @JvmStatic external fun pause(on: Boolean)
    @JvmStatic external fun log(clear: Boolean): String
    @JvmStatic external fun open(settings: Array<ByteArray>, target: Target): Long
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun cancel(handle: Long)
    @JvmStatic external fun family(handle: Long): String
    @JvmStatic external fun run(handle: Long, settings: Array<ByteArray>, images: Array<ByteArray>, sizes: IntArray, roles: IntArray, target: Target): Int
    @JvmStatic external fun upscale(model: String, backend: String?, threads: Int, tile: Int, rgb: ByteArray, width: Int, height: Int, target: Target): Int

    fun bytes(settings: List<String>): Array<ByteArray> = Array(settings.size) { settings[it].toByteArray() }
}

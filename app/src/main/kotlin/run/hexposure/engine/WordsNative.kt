package run.hexposure.engine

/** The small language model in C++, see native/words. Only its own process loads it. */
internal object WordsNative {
    init { System.loadLibrary("gravenwords") }

    external fun open(path: String, threads: Int, room: Int): Long
    external fun write(handle: Long, head: ByteArray, tail: ByteArray, most: Int, warmth: Float, seed: Int, sure: Float): ByteArray?
    external fun soFar(handle: Long): ByteArray
    external fun stop(handle: Long)
    external fun close(handle: Long)
}

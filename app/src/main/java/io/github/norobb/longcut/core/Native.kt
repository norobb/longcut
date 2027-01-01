package io.github.norobb.longcut.core

import androidx.annotation.Keep

/** Rust core (`jni/`). Contract in docs/ARCHITECTURE.md. */
@Keep
object Native {
    init { System.loadLibrary("longcut") }
    external fun open(root: String): Long
    external fun openCells(packet: ByteArray): Long
    external fun call(handle: Long, req: ByteArray): ByteArray?
    external fun close(handle: Long)
}

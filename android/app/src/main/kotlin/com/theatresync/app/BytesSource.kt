package com.theatresync.app

import com.theatresync.core.MediaSource
import java.io.ByteArrayInputStream
import java.io.InputStream

/** A small file held in memory (e.g. the live Signature card's page and pictures), served by the phone's server. */
class BytesSource(private val bytes: ByteArray, override val title: String, override val mimeType: String) : MediaSource {
    override val sizeBytes: Long get() = bytes.size.toLong()
    override fun open(offset: Long): InputStream =
        ByteArrayInputStream(bytes, offset.coerceIn(0, sizeBytes).toInt(), (sizeBytes - offset).coerceAtLeast(0).toInt())
}

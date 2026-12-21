package androidx.media3.exoplayer.rtsp

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Log
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * The local patch in RtpExtractor: a track is timed from its own first packet, whatever "rtptime"
 * the PLAY response's RTP-Info header announced. UniFi Protect announces rtptime=0 for every
 * track; believing it stamped the audio hours ahead of the video (whose readers ignore the value),
 * and full-screen playback with audio stalled in buffering.
 */
class RtpExtractorFirstTimestampTest {

    // The Opus reader warns about the first packet's sequence number, and Media3's logger can't
    // format a message with the JVM stubs of android.util.Log that unit tests run on.
    @Before
    fun silenceMediaLog() = Log.setLogLevel(Log.LOG_LEVEL_OFF)

    @After
    fun restoreMediaLog() = Log.setLogLevel(Log.LOG_LEVEL_ALL)

    /** Records the presentation time of every sample the extractor emits. */
    private class Sink : ExtractorOutput, TrackOutput {
        val timesUs = mutableListOf<Long>()

        override fun track(id: Int, type: Int): TrackOutput = this
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) = Unit
        override fun format(format: Format) = Unit

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
            input.read(ByteArray(length), 0, length)

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            timesUs += timeUs
        }
    }

    private class Bytes(private val data: ByteArray) : DataReader {
        private var position = 0

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= data.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, data.size - position)
            data.copyInto(buffer, offset, position, position + count)
            position += count
            return count
        }
    }

    private fun opusExtractor() = RtpExtractor(
        RtpPayloadFormat(
            Format.Builder().setSampleMimeType(MimeTypes.AUDIO_OPUS).setChannelCount(2).setSampleRate(48_000).build(),
            /* rtpPayloadType= */ 96,
            /* clockRate= */ 48_000,
            emptyMap(),
            RtpPayloadFormat.RTP_MEDIA_OPUS,
        ),
        /* trackId= */ 1,
    )

    /** Feeds one 20 ms Opus packet per RTP timestamp, in sequence, and returns the sample times. */
    private fun sampleTimesUs(extractor: RtpExtractor, firstSequenceNumber: Int, rtpTimestamps: List<Long>): List<Long> {
        val sink = Sink()
        extractor.init(sink)
        rtpTimestamps.forEachIndexed { i, timestamp ->
            val packet = RtpPacket.Builder()
                .setPayloadType(96)
                .setSequenceNumber(firstSequenceNumber + i)
                .setTimestamp(timestamp)
                .setSsrc(0x1234)
                .setPayloadData(byteArrayOf(0x78, 1, 2, 3, 4, 5, 6, 7, 8, 9))
                .build()
            val wire = ByteArray(RtpPacket.MIN_HEADER_SIZE + 10)
            packet.writeToBuffer(wire, 0, wire.size)
            extractor.read(DefaultExtractorInput(Bytes(wire), 0, wire.size.toLong()), PositionHolder())
        }
        return sink.timesUs
    }

    // The numbers of a real session: RTP-Info said "seq=15209;rtptime=0", the first audio packet
    // carried sequence number 43489 and RTP timestamp 2667755050 (15.4 hours at 48 kHz).
    private val observed = listOf(2_667_755_050L, 2_667_756_010L, 2_667_756_970L)

    @Test
    fun `audio starts at zero when RTP-Info announced an rtptime the stream does not use`() {
        val extractor = opusExtractor()
        extractor.setFirstTimestamp(0)
        extractor.setFirstSequenceNumber(15_209)

        assertEquals(listOf(0L, 20_000L, 40_000L), sampleTimesUs(extractor, 43_489, observed))
    }

    @Test
    fun `audio starts at zero when the PLAY response had no RTP-Info`() {
        assertEquals(listOf(0L, 20_000L, 40_000L), sampleTimesUs(opusExtractor(), 43_489, observed))
    }

    @Test
    fun `a matching rtptime gives the same times as before`() {
        val extractor = opusExtractor()
        extractor.setFirstTimestamp(observed.first())
        extractor.setFirstSequenceNumber(43_489)

        assertEquals(listOf(0L, 20_000L, 40_000L), sampleTimesUs(extractor, 43_489, observed))
    }
}

package io.github.norobb.longcut

import com.sun.net.httpserver.HttpServer
import io.github.norobb.longcut.data.LoadError
import io.github.norobb.longcut.data.RegionException
import io.github.norobb.longcut.voice.Gender
import io.github.norobb.longcut.voice.Line
import io.github.norobb.longcut.voice.NeuralOutput
import io.github.norobb.longcut.voice.Speaker
import io.github.norobb.longcut.voice.SystemOutput
import io.github.norobb.longcut.voice.VoiceInfo
import io.github.norobb.longcut.voice.VoiceModel
import io.github.norobb.longcut.voice.VoiceState
import io.github.norobb.longcut.voice.closed
import io.github.norobb.longcut.voice.inSentence
import io.github.norobb.longcut.voice.offlineVoices
import io.github.norobb.longcut.voice.pickVoice
import io.github.norobb.longcut.voice.spokenName
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.Locale
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Instead of sound: what would be spoken ends up in the log. */
    private val log = mutableListOf<String>()
    private var end: (() -> Unit)? = null
    private var systemWorks = true
    private val ready = mutableSetOf<String>()
    private var computing: (() -> Unit)? = null
    private var call = false
    /** The natural voice is installed. */
    private var natural = false
    private var timer: (() -> Unit)? = null

    private val speaker = Speaker(
        system = object : SystemOutput {
            override fun play(line: Line, done: (Boolean) -> Unit) {
                if (!systemWorks) return done(false)
                log += "system ${line.text}"
                end = { done(true) }
            }
            override fun stop() { log += "system stop" }
            override fun close() { log += "closed" }
        },
        neural = object : NeuralOutput {
            override fun speaks(line: Line) = natural
            override fun prepare(line: Line, then: () -> Unit) {
                computing = { ready += line.text; then() }
            }
            override fun play(line: Line, done: () -> Unit): Boolean {
                if (line.text !in ready) return false
                log += "neural ${line.text}"
                end = done
                return true
            }
            override fun stop() {}
            override fun close() {}
        },
        duck = { log += if (it) "duck" else "unduck" },
        allowed = { !call },
        later = { _, then -> timer = then },
    )

    private fun say(text: String, urgent: Boolean = false) = speaker.speak(text, Locale.GERMANY, urgent)
    private fun spoken() = log.filter { it.startsWith("system ") && it != "system stop" || it.startsWith("neural ") }

    @Test fun preparedLineUsesNeuralVoice() {
        speaker.prepare("links", Locale.GERMANY)
        computing!!()
        say("links")
        assertEquals(listOf("neural links"), spoken())
    }

    @Test fun unpreparedLineSpeaksAtOnceWithSystemVoice() {
        speaker.prepare("links", Locale.GERMANY)
        say("links")
        assertEquals(listOf("system links"), spoken())
    }

    @Test fun oneVoiceForTheWholeDrive() {
        natural = true
        say("links")
        assertEquals(emptyList<String>(), spoken())
        computing!!()
        assertEquals(listOf("neural links"), spoken())
        // The clock running out afterwards says nothing twice.
        timer!!()
        assertEquals(1, spoken().size)
        end!!()
        // Too slow this time, and what is urgent never waits.
        say("rechts")
        timer!!()
        assertEquals("system rechts", spoken().last())
        val late = computing!!
        say("halt", urgent = true)
        assertEquals("system halt", spoken().last())
        late()
        assertEquals(3, spoken().size)
    }

    @Test fun signsAreReadAsTheyAreSaid() {
        assertEquals("Calle Mayor", spokenName("C/ Mayor"))
        assertEquals("Mönckebergstraße", spokenName("Mönckebergstr."))
        assertEquals("A 7", spokenName("A7"))
        assertEquals("CV 736", spokenName("CV-736"))
        assertEquals("Avenida del Mar", spokenName("Avda. del Mar; N-332"))
        assertEquals("Rue 1", spokenName("Rue 1"))
        assertEquals("turn left onto A 7", inSentence("Turn left onto A 7"))
        assertEquals("A 7", inSentence("A 7"))
        assertEquals("Now turn left.", closed("Now turn left"))
        assertEquals("Hola.", closed("Hola."))
        assertEquals("", closed(" "))
    }

    @Test fun aChosenVoiceWinsAndTinnyOnesLose() {
        val all = listOf(voice("de-de-female-old", Locale.GERMANY, 100), voice("de-de-x-good", Locale.GERMANY, 400), voice("de-de-x-other", Locale.GERMANY, 300))
        assertEquals("de-de-x-good", pickVoice(all, Locale.GERMANY, Gender.FEMALE)?.name)
        assertEquals("de-de-x-other", pickVoice(all, Locale.GERMANY, Gender.FEMALE, "de-de-x-other")?.name)
        assertEquals("de-de-x-good", pickVoice(all, Locale.GERMANY, Gender.FEMALE, "gone")?.name)
        assertEquals("de-de-female-old", pickVoice(all.take(1), Locale.GERMANY, Gender.MALE)?.name)
        assertEquals(listOf("de-de-x-good", "de-de-x-other", "de-de-female-old"), offlineVoices(all, Locale.GERMANY).map { it.name })
    }

    @Test fun newLineReplacesTheWaitingOne() {
        say("eins")
        say("zwei")
        say("drei")
        end!!()
        assertEquals(listOf("system eins", "system drei"), spoken())
        end!!()
        assertEquals(VoiceState.IDLE, speaker.state.value)
        assertEquals("unduck", log.last())
    }

    @Test fun urgentLineCutsInAndDropsTheWaitingOne() {
        say("eins")
        say("zwei")
        val old = end!!
        say("halt", urgent = true)
        assertTrue("system stop" in log)
        old()
        assertEquals(VoiceState.SPEAKING, speaker.state.value)
        end!!()
        assertEquals(listOf("system eins", "system halt"), spoken())
        assertEquals(VoiceState.IDLE, speaker.state.value)
    }

    @Test fun withoutSystemVoiceItWaitsForTheNeuralOne() {
        systemWorks = false
        say("links")
        assertEquals(emptyList<String>(), spoken())
        computing!!()
        assertEquals(listOf("neural links"), spoken())
    }

    @Test fun staysQuietDuringCalls() {
        say("eins")
        say("zwei")
        call = true
        end!!()
        say("drei")
        assertEquals(listOf("system eins"), spoken())
        assertEquals(VoiceState.IDLE, speaker.state.value)
    }

    @Test fun closeLetsTheLastLineFinish() {
        say("da")
        speaker.close()
        assertFalse("closed" in log)
        end!!()
        assertTrue("closed" in log)
    }

    private fun voice(name: String, locale: Locale, quality: Int = 300, network: Boolean = false, features: Set<String> = emptySet()) =
        VoiceInfo(name, locale, quality, 300, network, features)

    @Test fun picksOfflineVoiceByGenderThenCountryThenQuality() {
        val all = listOf(
            voice("de-de-x-online", Locale.GERMANY, 500, network = true),
            voice("de-de-x-missing", Locale.GERMANY, 500, features = setOf("notInstalled")),
            voice("de-de-female-1", Locale.GERMANY, 400),
            voice("de-de-x-plain", Locale.GERMANY, 500),
            voice("de-at-x", Locale.forLanguageTag("de-AT"), 500, features = setOf("gender=male")),
            voice("en-us-male", Locale.US, 500),
        )
        assertEquals("de-de-female-1", pickVoice(all, Locale.GERMANY, Gender.FEMALE)?.name)
        assertEquals("de-at-x", pickVoice(all, Locale.GERMANY, Gender.MALE)?.name)
        assertEquals("de-de-x-plain", pickVoice(all - all[4], Locale.GERMANY, Gender.MALE)?.name)
        assertNull(pickVoice(all, Locale.FRANCE, Gender.MALE))
    }

    private val names = listOf(
        "duration_predictor.int8.onnx", "text_encoder.int8.onnx", "vector_estimator.int8.onnx", "vocoder.int8.onnx",
        "tts.json", "unicode_indexer.bin", "voice.bin",
    )

    private fun archive(): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(BZip2CompressorOutputStream(out)).use { tar ->
            (names + "../evil").forEach {
                val body = it.encodeToByteArray()
                tar.putArchiveEntry(TarArchiveEntry("model/$it").apply { size = body.size.toLong() })
                tar.write(body)
                tar.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun installsOnlyWithMatchingChecksumAndResumes() {
        val data = archive()
        val ranges = mutableListOf<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x ->
            val range = x.requestHeaders.getFirst("Range")
            ranges += range
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            if (range != null) x.responseHeaders.add("Content-Range", "bytes $from-${data.size - 1}/${data.size}")
            x.sendResponseHeaders(if (range == null) 200 else 206, (data.size - from).toLong())
            x.responseBody.use { it.write(data, from, data.size - from) }
        }
        server.start()
        try {
            val root = tmp.root
            val url = "http://127.0.0.1:${server.address.port}/m"
            val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            fun load(sum: String) = VoiceModel.download(root, url, data.size.toLong(), sum, { Long.MAX_VALUE })

            val error = runCatching { load("0".repeat(64)) }.exceptionOrNull() as RegionException
            assertEquals(LoadError.CORRUPT, error.error)
            assertFalse(VoiceModel.installed(root))
            assertFalse(root.resolve("voice/model.part").exists())

            root.resolve("voice/model.part").writeBytes(data.copyOf(10))
            load(sha)
            assertEquals("bytes=10-", ranges.last())
            assertTrue(VoiceModel.installed(root))
            assertFalse(root.resolve("voice/model.part").exists())
            assertFalse(root.resolve("voice/evil").exists())

            VoiceModel.delete(root)
            assertFalse(VoiceModel.installed(root))
        } finally {
            server.stop(0)
        }
    }
}

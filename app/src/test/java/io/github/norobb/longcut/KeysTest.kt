package io.github.norobb.longcut

import com.sun.net.httpserver.HttpServer
import io.github.norobb.longcut.core.Profile
import io.github.norobb.longcut.data.AiAccount
import io.github.norobb.longcut.data.AiError
import io.github.norobb.longcut.data.AiException
import io.github.norobb.longcut.data.AiProvider
import io.github.norobb.longcut.data.OPENROUTER
import io.github.norobb.longcut.data.Wish
import io.github.norobb.longcut.data.checkTomtom
import io.github.norobb.longcut.ui.welcome.Goal
import io.github.norobb.longcut.ui.welcome.Service
import io.github.norobb.longcut.ui.welcome.goal
import java.net.InetSocketAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeysTest {
    @Test fun aWishBecomesAPlaceARoundOrNothing() {
        assertEquals(Goal.PLACE, Wish(Profile.FOOT, 60, "Castell", emptySet()).goal)
        assertEquals(Goal.ROUND, Wish(null, 60, null, emptySet()).goal)
        assertEquals(Goal.ROUND, Wish(null, null, null, emptySet(), listOf(1)).goal)
        assertEquals(Goal.NOTHING, Wish(Profile.CAR, null, null, emptySet()).goal)
    }

    @Test fun eachSavedAccountBelongsToOnePage() {
        val router = AiAccount(AiProvider.COMPATIBLE, "k", "m", OPENROUTER)
        val own = AiAccount(AiProvider.COMPATIBLE, "k", "m", "https://host/v1")
        assertEquals(listOf(Service.OPENROUTER_FREE), Service.entries.filter { it.holds(router) })
        assertEquals(listOf(Service.OWN), Service.entries.filter { it.holds(own) })
        assertEquals(listOf(Service.GEMINI), Service.entries.filter { it.holds(AiAccount(AiProvider.GEMINI, "k")) })
        assertFalse(Service.entries.any { it.holds(null) })
    }

    @Test fun tomtomAnswersBecomeErrors() {
        var code = 200
        var query = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x -> query = x.requestURI.query; x.sendResponseHeaders(code, -1); x.close() }
        server.start()
        try {
            fun error(key: String) = try {
                checkTomtom(key, "http://127.0.0.1:${server.address.port}"); null
            } catch (e: AiException) {
                e.error
            }
            assertEquals(null, error("abc123"))
            assertTrue(query.endsWith("key=abc123"))
            code = 403
            assertEquals(AiError.KEY, error("abc123"))
            code = 429
            assertEquals(AiError.LIMIT, error("abc123"))
            // Characters that could rebuild the address do not even go out.
            query = ""
            assertEquals(AiError.KEY, error("a&point=1"))
            assertEquals("", query)
        } finally {
            server.stop(0)
        }
    }
}

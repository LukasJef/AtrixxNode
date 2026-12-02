package org.atrixx.node

import kotlinx.coroutines.runBlocking
import org.atrixx.node.content.Modrinth
import org.atrixx.node.install.ArclightProvider
import org.atrixx.node.install.Mojang
import org.atrixx.node.install.QuiltProvider
import org.atrixx.node.server.Loader
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Live checks for the loaders and lookups added in 0.2. Run with -Pliveapi. */
class NewLoadersLiveTest {
    init { assumeTrue("live API tests disabled", System.getProperty("liveapi") == "true") }

    @Test fun snapshots() = runBlocking {
        val s = Mojang.snapshots(); println("Snapshots: ${s.take(3)}"); assertTrue(s.isNotEmpty())
    }

    @Test fun quilt() = runBlocking {
        val g = QuiltProvider.gameVersions(); println("Quilt: ${g.take(5)}"); assertTrue("1.21.1" in g)
        val l = QuiltProvider.loaderVersions("1.21.1"); println("Quilt loaders: ${l.take(3)}"); assertTrue(l.first().none { it == 'b' })
    }

    @Test fun arclight() = runBlocking {
        val g = ArclightProvider.gameVersions(); println("Arclight: $g"); assertTrue("1.21.1" in g)
        val l = ArclightProvider.loaderVersions("1.21.1"); println("Arclight 1.21.1: ${l.map(ArclightProvider::label)}")
        assertTrue(l.first().startsWith("neoforge|"))
    }

    @Test fun clientOnlyLookup() = runBlocking {
        val sodium = Modrinth.versions("AANobbMI", Loader.FABRIC, "1.21.1").first().hash!!
        val lithium = Modrinth.versions("gvQqBUqZ", Loader.FABRIC, "1.21.1").first().hash!!
        val clientOnly = Modrinth.clientOnly(listOf(sodium, lithium))
        println("client-only: $clientOnly")
        assertTrue(sodium in clientOnly)
        assertTrue(lithium !in clientOnly)
    }
}

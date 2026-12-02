package org.atrixx.node

import kotlinx.coroutines.runBlocking
import org.atrixx.node.content.CurseForge
import org.atrixx.node.content.Modrinth
import org.atrixx.node.install.FabricProvider
import org.atrixx.node.install.ForgeProvider
import org.atrixx.node.install.Mojang
import org.atrixx.node.install.NeoForgeProvider
import org.atrixx.node.install.PaperProvider
import org.atrixx.node.install.PurpurProvider
import org.atrixx.node.install.VersionComparator
import org.atrixx.node.server.ContentKind
import org.atrixx.node.server.Loader
import org.atrixx.node.tunnel.PlayitApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Hits the real public APIs to verify our parsing matches their responses.
 * Run with: ./gradlew :app:testDebugUnitTest -Pliveapi
 */
class LiveApiTest {
    init { assumeTrue("live API tests disabled", System.getProperty("liveapi") == "true") }

    @Test fun versionCompare() {
        assertTrue(VersionComparator.compare("1.21.10", "1.21.9") > 0)
        assertTrue(VersionComparator.compare("26.1", "1.21.11") > 0)
        assertEquals("1.21.1", NeoForgeProvider.mcFor("21.1.268"))
        assertEquals("1.21", NeoForgeProvider.mcFor("21.0.167"))
        assertEquals("26.3", NeoForgeProvider.mcFor("26.3.0.119"))
        assertEquals("26.1.2", NeoForgeProvider.mcFor("26.1.2.130"))
    }

    @Test fun mojang() = runBlocking {
        val rel = Mojang.releases()
        println("Mojang latest: ${rel.take(3)}")
        assertTrue(rel.contains("1.20.1"))
        assertEquals(17, Mojang.javaMajor("1.20.1"))
        assertEquals(21, Mojang.javaMajor("1.21.4"))
        println("Java for ${rel.first()}: ${Mojang.javaMajor(rel.first())}")
    }

    @Test fun loaders() = runBlocking {
        val paper = PaperProvider.gameVersions(); println("Paper: ${paper.take(5)}"); assertTrue("1.21.4" in paper)
        val purpur = PurpurProvider.gameVersions(); println("Purpur: ${purpur.take(5)}"); assertTrue(purpur.isNotEmpty())
        val fabric = FabricProvider.gameVersions(); println("Fabric: ${fabric.take(5)}"); assertTrue("1.20.1" in fabric)
        println("Fabric loader 1.20.1: ${FabricProvider.loaderVersions("1.20.1").take(3)}")
        val forge = ForgeProvider.gameVersions(); println("Forge: ${forge.take(5)}"); assertTrue("1.20.1" in forge)
        val fl = ForgeProvider.loaderVersions("1.20.1"); println("Forge 1.20.1: ${fl.take(3)}"); assertTrue(fl.first().startsWith("47."))
        val neo = NeoForgeProvider.gameVersions(); println("NeoForge: ${neo.take(5)}"); assertTrue("1.21.1" in neo)
        println("NeoForge 1.21.1: ${NeoForgeProvider.loaderVersions("1.21.1").take(3)}")
    }

    @Test fun modrinth() = runBlocking {
        val mods = Modrinth.search("lithium", Loader.FABRIC, "1.21.1", ContentKind.MODS)
        println("Modrinth mods: ${mods.take(3).map { it.title }}"); assertTrue(mods.isNotEmpty())
        val v = Modrinth.versions(mods.first().id, Loader.FABRIC, "1.21.1")
        println("first file: ${v.first().fileName} deps=${v.first().requiredDeps}"); assertTrue(v.first().url != null)
        val plugins = Modrinth.search("", Loader.PAPER, "1.21.4", ContentKind.PLUGINS)
        println("Modrinth plugins: ${plugins.take(3).map { it.title }}"); assertTrue(plugins.isNotEmpty())
        val packs = Modrinth.search("", null, null, ContentKind.MODS, modpack = true)
        println("Modrinth packs: ${packs.take(3).map { it.title }}"); assertTrue(packs.isNotEmpty())
    }

    @Test fun curseforge() = runBlocking {
        assumeTrue("no CurseForge key", CurseForge.available)
        val mods = CurseForge.search("jei", Loader.FORGE, "1.20.1", ContentKind.MODS)
        println("CF mods: ${mods.take(3).map { it.title }}"); assertTrue(mods.isNotEmpty())
        val files = CurseForge.files(mods.first().id, Loader.FORGE, "1.20.1")
        println("CF file: ${files.firstOrNull()?.fileName} url=${files.firstOrNull()?.url != null}"); assertTrue(files.isNotEmpty())
        val packs = CurseForge.search("", null, null, ContentKind.MODS, modpack = true)
        println("CF packs: ${packs.take(3).map { it.title }}"); assertTrue(packs.isNotEmpty())
    }

    @Test fun playitClaimSetup() = runBlocking {
        // A fresh code that nobody visits just reports WaitingForUserVisit; it expires on its own.
        val state = PlayitApi().claimSetup(PlayitApi.newClaimCode())
        println("playit claim/setup -> $state")
        assertTrue(state in setOf("WaitingForUserVisit", "WaitingForUser"))
    }
}

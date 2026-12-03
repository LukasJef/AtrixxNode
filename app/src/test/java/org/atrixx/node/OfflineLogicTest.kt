package org.atrixx.node

import org.atrixx.node.server.ConsoleBuffer
import org.atrixx.node.server.PlayerTools
import org.atrixx.node.server.PropertyCatalog
import org.atrixx.node.server.WorldManager
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure logic, no network. */
class OfflineLogicTest {
    @Test fun inventoryModernFormat() {
        val snbt = """[{Slot: 0b, id: "minecraft:diamond_sword", count: 1, components: {"minecraft:enchantments": {levels: {"minecraft:sharpness": 5}}}}, """ +
            """{Slot: 1b, id: "minecraft:shulker_box", count: 1, components: {"minecraft:container": [{slot: 0, item: {id: "minecraft:stone", count: 64}}]}}, """ +
            """{Slot: 9b, id: "minecraft:oak_log", count: 32}, {Slot: 100b, id: "minecraft:iron_boots", count: 1}]"""
        val items = PlayerTools.parseItems(snbt)
        assertEquals(4, items.size)
        assertEquals("minecraft:diamond_sword", items[0].id)
        assertEquals("Diamond Sword", items[0].name)
        assertEquals("minecraft:shulker_box", items[1].id) // not the stone inside it
        assertEquals(32, items[2].count)
        assertEquals(100, items[3].slot)
    }

    @Test fun inventoryLegacyFormat() {
        val items = PlayerTools.parseItems("""[{Slot: 3b, id: "minecraft:bread", Count: 12b, tag: {display: {Name: '{"text":"Pão"}'}}}]""")
        assertEquals(listOf(Triple(3, "minecraft:bread", 12)), items.map { Triple(it.slot, it.id, it.count) })
        assertTrue(PlayerTools.parseItems("[]").isEmpty())
    }

    @Test fun motdEscaping() {
        val text = "§aHello §lWorld\nČeský server"
        val stored = PropertyCatalog.escape(text)
        assertTrue(stored.all { it.code in 32..126 })
        assertEquals(text, PropertyCatalog.unescape(stored))
        assertEquals("§6A Minecraft Server", PropertyCatalog.unescape("\u00a76A Minecraft Server"))
    }

    @Test fun consoleSince() {
        val b = ConsoleBuffer(3)
        repeat(5) { b.add("line $it") }
        val (all, next) = b.since(0)
        assertEquals(listOf("line 2", "line 3", "line 4"), all)
        assertEquals(5L, next)
        b.add("line 5")
        assertEquals(listOf("line 5") to 6L, b.since(5))
        assertEquals(emptyList<String>() to 6L, b.since(6))
    }

    @Test fun importWorldFromNestedZip() {
        val root = kotlin.io.path.createTempDirectory("atx").toFile()
        val server = File(root, "srv").apply { mkdirs() }
        File(server, "world/region").mkdirs(); File(server, "world/old.txt").writeText("old")
        val zip = File(root, "w.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            listOf("saves/My World/level.dat", "saves/My World/region/r.0.0.mca", "saves/My World_nether/DIM-1/region/r.mca", "saves/other/x.txt", "saves/My World/session.lock")
                .forEach { z.putNextEntry(ZipEntry(it)); z.write(1); z.closeEntry() }
        }
        WorldManager(server, File(root, "backups")).importWorld(zip)
        assertTrue(File(server, "world/level.dat").isFile)
        assertTrue(File(server, "world/region/r.0.0.mca").isFile)
        assertTrue(File(server, "world_nether/DIM-1/region/r.mca").isFile)
        assertTrue(!File(server, "world/old.txt").exists())
        assertTrue(!File(server, "world/session.lock").exists())
        assertTrue(!File(server, "other").exists())
        root.deleteRecursively()
    }
}

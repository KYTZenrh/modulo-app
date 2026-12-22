package dev.modulo.app.addons

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every bundled add-on manifest must pass the same validation the installer applies. */
class BundledManifestsTest {
    private val root = File("src/main/assets/catalog/addons")

    @Test fun allBundledManifestsAreValid() {
        val dirs = root.listFiles { f -> File(f, "modulo.json").isFile }.orEmpty()
        assertTrue("bundled add-ons found in ${root.absolutePath}", dirs.size >= 7)
        for (d in dirs) {
            val m = Manifest.parse(File(d, "modulo.json").readText())
            assertEquals("folder name = id", d.name, m.id)
            for (f in m.files) assertTrue("${m.id}: listed file $f exists", File(d, f).isFile)
        }
    }

    @Test fun spicetifyEquivalentsDeclareMinimalPermissions() {
        val expected = mapOf(
            "trashbin" to setOf("player:read", "player:control", "ui", "storage"),
            "loopy-loop" to setOf("player:read", "player:control", "ui"),
            "playback-speed" to setOf("player:read", "player:control", "ui"),
            "queue-tools" to setOf("player:read", "queue", "ui"),
            "playlist-check" to setOf("library:read", "ui"),
            "listening-stats" to setOf("library:read"),
            "cover-ambience" to emptySet(),
        )
        for ((id, perms) in expected) {
            val m = Manifest.parse(File(root, "$id/modulo.json").readText())
            assertEquals(id, perms, m.permissions.toSet())
            assertTrue("$id: no network", m.network.isEmpty())
        }
    }
}

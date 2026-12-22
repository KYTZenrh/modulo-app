package dev.modulo.app.addons

import dev.modulo.app.core.JSON
import dev.modulo.app.core.arr
import dev.modulo.app.core.get
import dev.modulo.app.core.str
import kotlinx.serialization.json.JsonObject

/**
 * `modulo.json` – the add-on manifest (schema documented in README "Manifest schema").
 * Validation is strict: an add-on with a bad manifest is never installed or loaded.
 */
class Manifest private constructor(val json: JsonObject) {
    val id: String = checkId(json["id"].str() ?: fail("id is required"))
    val name: String = json["name"].str()?.takeIf { it.length in 1..80 } ?: fail("name is required (1-80 chars)")
    val version: String = json["version"].str()?.takeIf { VERSION.matches(it) } ?: fail("version must be semver like 1.2.3")
    val type: String = json["type"].str()?.takeIf { it in TYPES } ?: fail("type must be one of $TYPES")
    val description: String = json["description"].str()?.take(500) ?: ""
    val author: String = json["author"].str()?.take(100) ?: ""
    val main: String = checkPath(json["main"].str() ?: fail("main is required"))
    val files: List<String> = json["files"].arr().map { checkPath(it.str() ?: fail("files must be strings")) }
    val permissions: List<String> = json["permissions"].arr().map { p ->
        (p.str() ?: fail("permissions must be strings")).also { if (it !in PERMISSIONS) fail("unknown permission '$it' (allowed: $PERMISSIONS)") }
    }.distinct()
    val network: List<String> = json["network"].arr().map { d ->
        (d.str()?.lowercase() ?: fail("network must be domain strings")).also { if (!DOMAIN.matches(it)) fail("bad network domain '$it'") }
    }.distinct()

    init {
        if (main !in files) fail("main '$main' must be listed in files")
        if ("modulo.json" !in files) fail("files must include modulo.json")
        if (files.size > AddonManager.MAX_FILES) fail("too many files")
        if (network.isNotEmpty() && "network" !in permissions) fail("network domains require the 'network' permission")
        if ("network" in permissions && network.isEmpty()) fail("'network' permission requires a list of network domains")
        when (type) {
            "theme" -> { if (!main.endsWith(".css")) fail("theme main must be a .css file"); if (permissions.isNotEmpty()) fail("themes cannot request permissions") }
            "snippet" -> { if (!main.endsWith(".css")) fail("snippet main must be a .css file"); if (permissions.isNotEmpty()) fail("snippets cannot request permissions") }
            "extension" -> if (!main.endsWith(".js")) fail("extension main must be a .js file")
            "app" -> {
                if (!main.endsWith(".html")) fail("app main must be an .html file")
                val a = json["app"] as? JsonObject ?: fail("apps need an \"app\": {\"title\": ...} block")
                if (a["title"].str().isNullOrBlank()) fail("app.title is required")
            }
        }
        (json["schemes"] as? JsonObject)?.forEach { (name, vars) ->
            if (name.length !in 1..40) fail("scheme name too long")
            (vars as? JsonObject ?: fail("scheme '$name' must be an object")).forEach { (k, v) ->
                if (!CSS_VAR.matches(k)) fail("scheme variable '$k' must look like --name")
                val value = v.str() ?: fail("scheme value for $k must be a string")
                if (value.length > 100 || value.contains(Regex("[;{}<>]|url\\(", RegexOption.IGNORE_CASE))) fail("scheme value for $k is not allowed")
            }
        }
    }

    companion object {
        val TYPES = setOf("theme", "snippet", "extension", "app")
        val PERMISSIONS = setOf("player:read", "player:control", "queue", "library:read", "library:write", "storage", "ui", "network")
        private val ID = Regex("^[a-z0-9][a-z0-9._-]{2,63}$")
        private val VERSION = Regex("^\\d+\\.\\d+\\.\\d+(-[0-9A-Za-z.]+)?$")
        private val DOMAIN = Regex("^(?=.{3,253}$)([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")
        private val CSS_VAR = Regex("^--[a-zA-Z0-9-]{1,60}$")
        private val PATH = Regex("^[A-Za-z0-9_-]+(?:/[A-Za-z0-9_.-]+)*\\.(js|css|html|json|svg|png|webp|txt|md)$|^[A-Za-z0-9_.-]+\\.(js|css|html|json|svg|png|webp|txt|md)$")

        private fun fail(msg: String): Nothing = throw IllegalArgumentException("Bad manifest: $msg")

        fun parse(text: String): Manifest {
            require(text.length <= 64 * 1024) { "Bad manifest: larger than 64 KB" }
            val j = runCatching { JSON.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: fail("not a JSON object")
            return Manifest(j)
        }

        fun checkId(id: String): String = id.takeIf { ID.matches(it) } ?: fail("id '$id' must be 3-64 chars of a-z 0-9 . _ -")

        fun checkPath(p: String): String {
            if (p.contains("..") || p.startsWith("/") || p.contains('\\') || !PATH.matches(p)) fail("file path '$p' is not allowed")
            return p
        }

        /** Compares dotted numeric versions; pre-release suffix sorts before the release. */
        fun compareVersions(a: String, b: String): Int {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val (x, y) = parts(a) to parts(b)
            for (i in 0 until maxOf(x.size, y.size)) { val d = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 }); if (d != 0) return d }
            return when { a.contains('-') && !b.contains('-') -> -1; !a.contains('-') && b.contains('-') -> 1; else -> 0 }
        }
    }
}

package dev.modulo.app.addons

import dev.modulo.app.BuildConfig
import dev.modulo.app.ModuloApp
import dev.modulo.app.core.JSON
import dev.modulo.app.core.JsonFile
import dev.modulo.app.core.arr
import dev.modulo.app.core.bool
import dev.modulo.app.core.get
import dev.modulo.app.core.obj
import dev.modulo.app.core.str
import dev.modulo.app.diag.Diagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Installs, updates, removes, enables and disables add-ons (themes, snippets, extensions, apps).
 *
 * Storage: files/modulo/addons/<id>/<files>, files/modulo/addon-state.json (versions, enabled,
 * granted permissions), files/modulo/addon-data/<id>.json (each extension's private storage).
 * Nothing here is reachable by add-on code except through the permission-checked bridge.
 */
class AddonManager(private val app: ModuloApp) {
    private val root = File(app.moduloDir, "addons").apply { mkdirs() }
    private val dataDir = File(app.moduloDir, "addon-data").apply { mkdirs() }
    private val stateFile = JsonFile(File(app.moduloDir, "addon-state.json"))
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var state: MutableMap<String, JsonObject> = (stateFile.read() as? JsonObject)?.mapValues { it.value as JsonObject }?.toMutableMap() ?: mutableMapOf()

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() { stateFile.write(JsonObject(state)); listeners.forEach { runCatching { it() } } }

    // ---------------- queries ----------------

    /** Installed add-ons with manifest + state. Invalid on-disk manifests are reported and disabled. */
    @Synchronized fun list(): List<JsonObject> = state.values.mapNotNull { s ->
        val id = s["id"].str() ?: return@mapNotNull null
        val manifest = runCatching { Manifest.parse(File(root, "$id/modulo.json").readText()) }.getOrElse { e ->
            if (s["enabled"].bool() == true) disable(id, "Invalid manifest on disk: ${e.message}", "BAD_MANIFEST")
            return@mapNotNull JsonObject(s + ("error" to JsonPrimitive("Invalid manifest: ${e.message}")))
        }
        JsonObject(s + ("manifest" to manifest.json))
    }.sortedBy { it["id"].str() }

    @Synchronized fun get(id: String): JsonObject? = state[id]
    fun isEnabled(id: String) = state[id]?.get("enabled").bool() == true

    fun permissions(id: String): Set<String> = state[id]?.get("permissions").arr().mapNotNull { it.str() }.toSet()
    fun networkDomains(id: String): Set<String> = state[id]?.get("network").arr().mapNotNull { it.str() }.toSet()

    /** Reads one file of an installed add-on (host only: used to load code/CSS into sandboxes). */
    fun readFile(id: String, path: String): String {
        requireInstalled(id)
        val f = safeFile(id, path)
        require(f.exists()) { "No file $path in $id" }
        return f.readText()
    }

    fun fileFor(id: String, path: String): File? = runCatching { safeFile(id, path) }.getOrNull()?.takeIf { it.isFile }

    // ---------------- catalog ----------------

    /** Catalog sources: the bundled one plus user-configured URLs. */
    fun catalogUrls(): List<String> = listOfNotNull(BUNDLED_CATALOG, BUNDLED_TEST_CATALOG.takeIf { BuildConfig.DEBUG }) +
        app.settings["catalogs"].arr().mapNotNull { it.str() }

    suspend fun fetchCatalog(url: String): JsonObject = withContext(Dispatchers.IO) {
        val text = if (url == BUNDLED_CATALOG || (url == BUNDLED_TEST_CATALOG && BuildConfig.DEBUG)) app.assets.open(url.removePrefix("bundled:")).bufferedReader().use { it.readText() }
        else fetchText(checkCatalogUrl(url), MAX_CATALOG_BYTES)
        val j = JSON.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("Catalog is not a JSON object")
        require(j["schemaVersion"]?.toString() == "1") { "Unsupported catalog schemaVersion" }
        val installed = state
        JsonObject(j + ("url" to JsonPrimitive(url)) + ("addons" to JsonArray(j["addons"].arr().filterIsInstance<JsonObject>().map { e ->
            val id = e["id"].str()
            val inst = id?.let { installed[it] }
            JsonObject(e + mapOf(
                "installedVersion" to (inst?.get("version") ?: JsonNull),
                "updateAvailable" to JsonPrimitive(inst != null && Manifest.compareVersions(e["version"].str() ?: "0", inst["version"].str() ?: "0") > 0),
            ))
        })))
    }

    /**
     * Installs (or updates) [entryId] from [catalogUrl]. [approved] must equal the permissions the
     * user saw and approved in the UI; installation fails if the package asks for anything else.
     */
    suspend fun install(catalogUrl: String, entryId: String, approved: List<String>, approvedNetwork: List<String>): JsonObject = withContext(Dispatchers.IO) {
        val catalog = fetchCatalog(catalogUrl)
        val entry = catalog["addons"].arr().filterIsInstance<JsonObject>().firstOrNull { it["id"].str() == entryId }
            ?: throw IllegalArgumentException("$entryId is not in that catalog")
        val base = requireNotNull(entry["baseUrl"].str()) { "Catalog entry has no baseUrl" }
        val files = entry["files"].arr().filterIsInstance<JsonObject>()
        require(files.any { it["path"].str() == "modulo.json" }) { "Package has no modulo.json" }
        require(files.size <= MAX_FILES) { "Too many files" }
        val contents = LinkedHashMap<String, ByteArray>()
        var total = 0L
        for (f in files) {
            val path = Manifest.checkPath(requireNotNull(f["path"].str()))
            val bytes = if (base.startsWith("bundled:")) {
                app.assets.open("catalog/" + base.removePrefix("bundled:") + path).use { it.readBytes() }
            } else fetchBytes(checkCatalogUrl(base + path), MAX_FILE_BYTES)
            val want = f["sha256"].str()?.lowercase() ?: throw IllegalArgumentException("$path has no sha256 in catalog")
            val got = sha256(bytes)
            if (got != want) throw IOException("Checksum mismatch for $path (catalog $want, downloaded $got)")
            total += bytes.size; require(total <= MAX_TOTAL_BYTES) { "Package too large" }
            contents[path] = bytes
        }
        val result = installFiles(contents, approved, approvedNetwork, source = catalogUrl)
        app.diagnostics.record(Diagnostics.Phase.ADDON, "installed", message = "$entryId ${result["version"].str()} from $catalogUrl")
        result
    }

    /** Validates and writes a package; shared by catalog install and config import. */
    @Synchronized fun installFiles(contents: Map<String, ByteArray>, approved: List<String>, approvedNetwork: List<String>, source: String, enabled: Boolean = true): JsonObject {
        val manifest = Manifest.parse(String(requireNotNull(contents["modulo.json"]) { "No modulo.json" }))
        for (p in manifest.files) require(p in contents) { "Manifest lists $p but the package does not contain it" }
        require(manifest.main in contents) { "Main file ${manifest.main} missing" }
        if (manifest.permissions.toSet() != approved.toSet() || manifest.network.toSet() != approvedNetwork.toSet()) {
            throw SecurityException("Package permissions ${manifest.permissions} ${manifest.network} differ from what was approved ($approved $approvedNetwork)")
        }
        val dir = File(root, manifest.id)
        val tmp = File(root, ".${manifest.id}.tmp").apply { deleteRecursively(); mkdirs() }
        contents.forEach { (path, bytes) -> File(tmp, Manifest.checkPath(path)).apply { parentFile?.mkdirs(); writeBytes(bytes) } }
        dir.deleteRecursively()
        check(tmp.renameTo(dir)) { "Could not move package into place" }
        val prev = state[manifest.id]
        state[manifest.id] = obj(
            "id" to manifest.id, "version" to manifest.version, "type" to manifest.type,
            "enabled" to (prev?.get("enabled").bool() ?: enabled), "permissions" to manifest.permissions, "network" to manifest.network,
            "source" to source, "installedAt" to System.currentTimeMillis(), "error" to null,
        )
        changed()
        return state[manifest.id]!!
    }

    @Synchronized fun uninstall(id: String) {
        requireInstalled(id)
        File(root, id).deleteRecursively()
        File(dataDir, "$id.json").delete()
        state.remove(id)
        if (app.settings.string("theme") == id) app.settings.update(obj("theme" to null, "colorScheme" to null))
        changed()
        app.diagnostics.record(Diagnostics.Phase.ADDON, "uninstalled", message = id)
    }

    @Synchronized fun setEnabled(id: String, on: Boolean) {
        requireInstalled(id)
        state[id] = JsonObject(state[id]!! + ("enabled" to JsonPrimitive(on)) + ("error" to JsonNull))
        changed()
    }

    /** Called when an add-on throws on load, hangs, or misbehaves: disable it and report (C5). */
    @Synchronized fun disable(id: String, reason: String, kind: String) {
        val s = state[id] ?: return
        state[id] = JsonObject(s + ("enabled" to JsonPrimitive(false)) + ("error" to JsonPrimitive("$kind: $reason")))
        changed()
        app.diagnostics.record(Diagnostics.Phase.ADDON, "disabled", kind = kind, message = "$id: $reason")
    }

    /** Removes ALL customization: add-ons, their data, and settings. The music library is kept. */
    @Synchronized fun restoreDefaults() {
        root.deleteRecursively(); root.mkdirs()
        dataDir.deleteRecursively(); dataDir.mkdirs()
        state.clear(); changed()
        app.settings.reset()
        app.diagnostics.record(Diagnostics.Phase.ADDON, "restore_defaults")
    }

    // ---------------- per-extension storage ----------------

    private fun requirePerm(id: String, perm: String) {
        require(isEnabled(id)) { "Add-on $id is not enabled" }
        if (perm !in permissions(id)) throw SecurityException("$id does not have the '$perm' permission")
    }

    @Synchronized fun storageGet(id: String, key: String): JsonElement {
        requirePerm(id, "storage")
        return ((JsonFile(File(dataDir, "$id.json")).read() as? JsonObject)?.get(key)) ?: JsonNull
    }

    @Synchronized fun storageSet(id: String, key: String, value: JsonElement?) {
        requirePerm(id, "storage")
        require(key.length in 1..200) { "Bad key" }
        val f = JsonFile(File(dataDir, "$id.json"))
        val cur = ((f.read() as? JsonObject) ?: JsonObject(emptyMap())).toMutableMap()
        if (value == null || value is JsonNull) cur.remove(key) else cur[key] = value
        val out = JsonObject(cur)
        require(out.toString().length <= MAX_STORAGE_BYTES) { "Storage limit (${MAX_STORAGE_BYTES / 1024} KB) exceeded" }
        f.write(out)
    }

    fun checkPermission(id: String, perm: String) = requirePerm(id, perm)

    // ---------------- permission-gated network ----------------

    /** fetch() for extensions: https only, host must be one of the add-on's approved domains (or a subdomain). */
    suspend fun netFetch(id: String, url: String, method: String, headers: Map<String, String>, body: String?): JsonObject = withContext(Dispatchers.IO) {
        requirePerm(id, "network")
        val m = method.uppercase()
        require(m in setOf("GET", "POST", "HEAD")) { "Method not allowed" }
        val client = app.http.newBuilder().followRedirects(false).followSslRedirects(false).cookieJar(okhttp3.CookieJar.NO_COOKIES).build()
        var target = url.toHttpUrlOrNull() ?: throw IllegalArgumentException("Bad URL")
        repeat(4) {
            checkDomain(id, target)   // checked again for every redirect hop
            val req = Request.Builder().url(target).method(m, if (m == "POST") (body ?: "").toRequestBody() else null).apply {
                headers.filterKeys { it.lowercase() !in BLOCKED_HEADERS }.forEach { (k, v) -> header(k, v) }
                header("User-Agent", "Modulo/${BuildConfig.VERSION_NAME} (extension $id)")
            }.build()
            client.newCall(req).execute().use { r ->
                if (r.isRedirect) {
                    val loc = r.header("Location") ?: throw IOException("Redirect without Location")
                    target = target.resolve(loc) ?: throw IOException("Bad redirect")
                } else {
                    val bytes = r.body.byteStream().use { readCapped(it, MAX_NET_BYTES + 1) }
                    require(bytes.size <= MAX_NET_BYTES) { "Response larger than ${MAX_NET_BYTES / 1024} KB" }
                    return@withContext obj("status" to r.code, "headers" to r.headers.toMap(), "body" to String(bytes), "url" to target.toString())
                }
            }
        }
        throw IOException("Too many redirects")
    }

    private fun checkDomain(id: String, u: okhttp3.HttpUrl) {
        require(u.isHttps) { "Only https URLs are allowed" }
        val host = u.host.lowercase()
        val ok = networkDomains(id).any { d -> host == d || host.endsWith(".$d") }
        if (!ok) throw SecurityException("$id may not contact $host (approved: ${networkDomains(id)})")
    }

    // ---------------- config export / import ----------------

    @Synchronized fun exportConfig(includeLibrary: Boolean): JsonObject = obj(
        "format" to "modulo-config", "version" to 1, "exportedAt" to System.currentTimeMillis(), "appVersion" to BuildConfig.VERSION_NAME,
        "settings" to app.settings.overrides(),
        "addons" to state.values.map { s ->
            val id = s["id"].str()!!
            val dir = File(root, id)
            obj("state" to s, "files" to dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).invariantSeparatorsPath to Base64.getEncoder().encodeToString(it.readBytes()) })
        },
        "addonData" to dataDir.listFiles().orEmpty().filter { it.extension == "json" }.associate { it.nameWithoutExtension to (runCatching { JSON.parseToJsonElement(it.readText()) }.getOrNull() ?: JsonNull) },
        "library" to if (includeLibrary) app.library.export() else null,
        "wrapped" to if (includeLibrary) app.wrapped.export() else null,
    )

    /** Replaces all customization with the exported one; library and Wrapped records are merged in. Every package is re-validated. */
    @Synchronized fun importConfig(j: JsonObject) {
        require(j["format"].str() == "modulo-config" && j["version"]?.toString() == "1") { "Not a Modulo config file" }
        val packages = j["addons"].arr().filterIsInstance<JsonObject>().map { a ->
            val files = (a["files"] as? JsonObject).orEmpty().mapValues { Base64.getDecoder().decode(it.value.str()) }
            val m = Manifest.parse(String(requireNotNull(files["modulo.json"]) { "Package without manifest" }))
            Triple(a["state"] as? JsonObject ?: obj(), files, m)
        }
        restoreDefaults()
        (j["settings"] as? JsonObject)?.let { s -> app.settings.update(JsonObject(s.filterKeys { it in dev.modulo.app.core.Settings.DEFAULTS })) }
        for ((st, files, m) in packages) installFiles(files, m.permissions, m.network, st["source"].str() ?: "import", enabled = st["enabled"].bool() ?: true)
        (j["addonData"] as? JsonObject)?.forEach { (id, data) -> if (id in state && data is JsonObject) JsonFile(File(dataDir, "$id.json")).write(data) }
        (j["library"] as? JsonObject)?.let { app.library.import(it) }
        (j["wrapped"] as? JsonObject)?.let { app.wrapped.import(it) }
        app.settings.update(obj("restoreAsked" to true))
        app.diagnostics.record(Diagnostics.Phase.ADDON, "config_imported", message = "${packages.size} add-ons")
    }

    // ---------------- helpers ----------------

    private fun requireInstalled(id: String) = require(id in state) { "Add-on $id is not installed" }

    private fun safeFile(id: String, path: String): File {
        Manifest.checkId(id)
        val f = File(File(root, id), Manifest.checkPath(path))
        require(f.canonicalPath.startsWith(File(root, id).canonicalPath + File.separator)) { "Path escapes add-on folder" }
        return f
    }

    private fun checkCatalogUrl(url: String): String {
        val u = url.toHttpUrlOrNull() ?: throw IllegalArgumentException("Bad catalog URL")
        val localDebug = BuildConfig.DEBUG && !u.isHttps && u.host in setOf("127.0.0.1", "localhost", "10.0.2.2")
        require(u.isHttps || localDebug) { "Catalog and package URLs must be https" }
        return url
    }

    private fun fetchText(url: String, max: Int) = String(fetchBytes(url, max))

    private fun fetchBytes(url: String, max: Int): ByteArray {
        app.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} for $url")
            val b = r.body.bytes(); require(b.size <= max) { "File too large: $url" }; return b
        }
    }

    companion object {
        const val BUNDLED_CATALOG = "bundled:catalog/index.json"
        /** Deliberately broken add-ons for acceptance test C5 (debug builds only). */
        const val BUNDLED_TEST_CATALOG = "bundled:catalog/test-index.json"
        const val MAX_FILES = 50
        const val MAX_FILE_BYTES = 2 * 1024 * 1024
        const val MAX_TOTAL_BYTES = 10L * 1024 * 1024
        const val MAX_CATALOG_BYTES = 1024 * 1024
        const val MAX_STORAGE_BYTES = 1024 * 1024
        const val MAX_NET_BYTES = 2 * 1024 * 1024
        val BLOCKED_HEADERS = setOf("cookie", "host", "user-agent", "proxy-authorization")
        /** Reads at most [max] bytes (InputStream.readNBytes needs API 33; minSdk is 26). */
        fun readCapped(input: java.io.InputStream, max: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
            while (out.size() < max) { val n = input.read(buf, 0, minOf(buf.size, max - out.size())); if (n < 0) break; out.write(buf, 0, n) }
            return out.toByteArray()
        }
        fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}

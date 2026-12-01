package com.awt.helper

import com.google.gson.*
import java.nio.file.*

val json: Gson = GsonBuilder().setPrettyPrinting().serializeNulls().create()
enum class FrameworkMode {
    EXISTING, REFERENCE, INSTALLED, BUILD_ONLY;

    val canServe: Boolean get() = this == EXISTING || this == INSTALLED
}
data class Dependency(val name: String = "", val version: String = "*", val url: String = "")
data class Manifest(
    var name: String = "PackageName", var version: String = "1.0.0",
    var minimum_awt_version: String = "27.0.0", var maximum_awt_version: String? = null,
    var author: String? = "Your Name", var type: Int = 1, var system_package: Int = 0,
    var description: String? = null, var icon: String? = null, var preview_image: String? = null,
    var license: String? = null, var license_url: String? = null,
    var dependencies: List<Dependency> = emptyList()
) {
    fun validate() {
        require(name.matches(Regex("[A-Za-z][A-Za-z0-9_]*"))) {
            "Package name must start with a letter and contain letters, digits or underscores (AWT folders and PHP identifiers)."
        }
        require(name.uppercase() !in setOf("CON", "PRN", "AUX", "NUL", "CLOCK$", *(1..9).flatMap { listOf("COM$it", "LPT$it") }.toTypedArray())) { "Reserved Windows folder name." }
        require(name.lowercase() !in setOf("class", "trait", "interface", "enum", "function", "namespace", "self", "parent", "static", "match", "readonly", "extends", "implements", "abstract", "final", "public", "protected", "private", "const", "new", "null", "true", "false", "int", "string", "bool", "float", "object", "mixed", "never", "void", "iterable", "array", "callable")) { "Package name is a reserved PHP identifier." }
        require(name.lowercase() !in setOf("build", "releases")) { "Package name conflicts with the build environment project folders." }
        require(name.length <= 128) { "Package name is too long." }
        listOf(version, minimum_awt_version).forEach { require(it.matches(VERSION)) { "Version must be an AWT version, e.g. 1.0.0 or 1.0.0-beta." } }
        maximum_awt_version?.let { require(it.matches(VERSION)) { "Invalid maximum AWT version." } }
        require(type in 0..2) { "Package type must be 0, 1 or 2." }
        require(system_package in 0..1) { "System package must be 0 or 1." }
        val seen = mutableSetOf<String>()
        dependencies.forEach {
            require(it.name.isNotBlank() && it.name != name && seen.add(it.name)) { "Dependency names must be nonempty, unique and different from this package." }
            require(it.version == "*" || it.version.trim().split(Regex("\\s+")).all { part -> part.matches(CONSTRAINT) }) { "Unsupported dependency constraint: ${it.version}. Use *, exact versions or comparisons separated by spaces." }
        }
    }
    companion object {
        val VERSION = Regex("\\d+(?:\\.\\d+){0,2}(?:-[0-9A-Za-z.-]+)?")
        val CONSTRAINT = Regex("(?:>=|<=|>|<|==|=|!=)?\\d+(?:\\.\\d+){0,2}(?:-[0-9A-Za-z.-]+)?")
        fun read(text: String): Manifest {
            val obj = JsonParser.parseString(text).asJsonObject
            for (key in listOf("name", "version", "minimum_awt_version")) require(obj.has(key) && obj[key].isJsonPrimitive && obj[key].asJsonPrimitive.isString) { "Manifest requires string $key." }
            require(obj.has("type") && obj["type"].isJsonPrimitive && obj["type"].asJsonPrimitive.isNumber && obj["type"].asString in listOf("0", "1", "2")) { "Invalid manifest type." }
            require(obj.has("dependencies") && obj["dependencies"].isJsonArray) { "Dependencies must be a list." }
            for (key in listOf("maximum_awt_version", "author", "description", "icon", "preview_image", "license", "license_url")) {
                obj[key]?.let { require(it.isJsonNull || it.isJsonPrimitive && it.asJsonPrimitive.isString) { "$key must be a string or null." } }
            }
            obj["system_package"]?.let {
                require(it.isJsonPrimitive && (it.asJsonPrimitive.isBoolean || it.asJsonPrimitive.isNumber && it.asString in listOf("0", "1"))) { "Invalid system_package." }
                if (it.asJsonPrimitive.isBoolean) obj.addProperty("system_package", if(it.asBoolean) 1 else 0)
            }
            obj["dependencies"].asJsonArray.forEach { d ->
                require(d.isJsonObject && d.asJsonObject["name"]?.let { it.isJsonPrimitive && it.asJsonPrimitive.isString } == true) { "Dependency requires string name." }
                for (k in listOf("version", "url")) d.asJsonObject[k]?.let { require(it.isJsonNull || it.isJsonPrimitive && it.asJsonPrimitive.isString) { "Dependency $k must be a string." } }
                if (d.asJsonObject["version"]?.isJsonNull != false) d.asJsonObject.addProperty("version", "*")
                if (d.asJsonObject["url"]?.isJsonNull != false) d.asJsonObject.addProperty("url", "")
            }
            return json.fromJson(obj, Manifest::class.java).also { it.validate() }
        }
    }
}
data class HelperConfig(
    var schema: Int = 1, var packageName: String = "", var frameworkPath: String = "",
    var mode: FrameworkMode = FrameworkMode.EXISTING, var phpExecutable: String = "",
    var frameworkVersion: String? = null, var templateVersion: String = "", var buildVersion: String = "",
    var host: String = "localhost", var port: Int = 3000, var openBrowser: Boolean = true,
    var websiteName: String = "", var hostnamePath: String = "/",
    var databaseHostname: String? = null, var databasePort: Int? = null,
    var databaseName: String? = null, var databaseUsername: String? = null,
    var releaseFolder: String = "releases", var buildSaveFormat: String = "<name>-<version>",
    var deploymentAddress: String = "http://localhost:3000", var remoteInstallPath: String = "/dev/install",
    var fast: Boolean = false, var action: String = "install", var managedIncludePath: String? = null,
    var managedContentExclusion: String? = null,
    var managedDependencyIncludePaths: List<String> = emptyList()
) {
    internal fun packageDirectory(root: Path): Path {
        val name = Path.of(packageName)
        require(!name.isAbsolute && name.nameCount == 1 && name.toString() == packageName &&
            packageName !in listOf("", ".", "..")) {
            "The AWT Helper package directory is invalid."
        }
        return root.resolve(name)
    }

    fun save(root: Path) {
        val file = root.resolve(".awt/helper/helper.json")
        Files.createDirectories(file.parent)
        writeAtomic(file, json.toJson(this))
    }
    companion object {
        fun read(root: Path): HelperConfig? = root.resolve(".awt/helper/helper.json").takeIf { Files.isRegularFile(it) }?.let { json.fromJson(Files.readString(it), HelperConfig::class.java) }
    }
}

internal fun HelperConfig.targetFrameworkVersion(): String? {
    if (mode == FrameworkMode.BUILD_ONLY) return null
    val config = Path.of(frameworkPath).resolve("awt_data/config/awt_config.php")
    return if (Files.isRegularFile(config)) {
        Regex("""\bconst\s+AWT_VERSION\s*=\s*(['"])([^'"]+)\1\s*;""")
            .find(Files.readString(config))?.groupValues?.get(2)?.takeIf(Manifest.VERSION::matches)
    } else null
}
// Compare the numeric components and prerelease markers used by the framework's PHP version_compare.
internal fun compareAwtVersions(left: String, right: String): Int {
    val component = Regex("[0-9]+|[A-Za-z]+")
    val a = component.findAll(left).map { it.value }.toList()
    val b = component.findAll(right).map { it.value }.toList()
    for (index in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrNull(index)
        val y = b.getOrNull(index)
        val xNumber = x?.toBigIntegerOrNull()
        val yNumber = y?.toBigIntegerOrNull()
        val difference = when {
            xNumber != null && yNumber != null -> xNumber.compareTo(yNumber)
            x == null && yNumber != null -> -1
            y == null && xNumber != null -> 1
            else -> versionRank(x).compareTo(versionRank(y))
        }
        if (difference != 0) return difference
    }
    return 0
}

private fun versionRank(part: String?): Int = when {
    part == null || part.first().isDigit() -> 5
    part.startsWith("dev") -> 0
    part.startsWith("alpha") || part.startsWith("a") -> 1
    part.startsWith("beta") || part.startsWith("b") -> 2
    part.startsWith("RC") || part.startsWith("rc") -> 4
    part.startsWith("pl") || part.startsWith("p") -> 6
    else -> -1
}

data class InstallationInput(val website: String, val hostPath: String) {
    fun validate() {
        require(website.isNotBlank()) { "Website name is required." }
        require(website.none { it.isISOControl() }) { "Website name must not contain control characters." }
        require(hostPath.startsWith('/') && !hostPath.contains("..") && hostPath.none {
            it in "?#\\" || it.isISOControl()
        }) { "Website URL path must begin with /." }
    }
}
object Commands {
    fun build(deploy: Boolean, fast: Boolean, action: String = "install") = buildList {
        add("build/runtime/run.php")
        if (deploy) { add("--install"); add("--action=$action") }
        if (fast) add("--fast")
    }
    fun input(deploy: Boolean) = if (deploy) "" else "n\n"
    fun installerInput(installation: InstallationInput): String {
        installation.validate()
        fun quote(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        return "install type:\"sqlite\" name:" + quote(installation.website) + " path:" +
            quote(installation.hostPath) + "\nn\nn\n"
    }
    fun server(config: HelperConfig) = listOf("-S", "${config.host}:${config.port}")
    fun runIsBuild(mode: FrameworkMode) = !mode.canServe
}
fun phpString(value: String) = "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"
fun validateFramework(path: Path, installed: Boolean) {
    for (file in listOf("awt", "public/index.php", "bootstrap/boot.php", "awt_src/classes/package/manifest/reader/ManifestReader.php", "awt_data/config/awt_config.php")) {
        require(Files.isRegularFile(path.resolve(file))) { "Invalid AWT installation: missing $file." }
    }
    if (installed) {
        val databaseConfig = path.resolve("awt_data/config/awt_db.php")
        require(Files.isRegularFile(databaseConfig)) { "Framework is not installed. Missing awt_data/config/awt_db.php." }
        val source=Files.readString(databaseConfig)
        val databaseType=Regex("const\\s+DB_TYPE\\s*=\\s*(['\"])([^'\"]*)\\1\\s*;").find(source)?.groupValues?.get(2)
        require(!databaseType.isNullOrBlank()) { "Framework is not installed or its DB_TYPE configuration is invalid." }
    }
}

fun writeAtomic(path: Path, content: String) {
    Files.createDirectories(path.parent)
    val temporary = Files.createTempFile(path.parent,".awt-helper-", ".tmp")
    try {
        Files.writeString(temporary,content)
        try { Files.move(temporary,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING) }
        catch(e: AtomicMoveNotSupportedException) { Files.move(temporary,path,StandardCopyOption.REPLACE_EXISTING) }
    } finally { Files.deleteIfExists(temporary) }
}
fun restrictSecrets(path: Path) {
    if(Files.getFileStore(path).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(path,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
}

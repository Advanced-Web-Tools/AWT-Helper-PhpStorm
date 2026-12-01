package com.awt.helper

import com.intellij.openapi.project.Project
import com.jetbrains.php.config.PhpProjectConfigurationFacade
import com.jetbrains.php.config.interpreters.PhpInterpreter
import com.jetbrains.php.config.interpreters.PhpInterpretersManagerImpl
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.progress.ProgressIndicator
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

object Php {
    internal fun selectedInterpreter(project: Project?): PhpInterpreter? {
        val defaults = ProjectManager.getInstance().defaultProject
        val selected = project?.let { PhpProjectConfigurationFacade.getInstance(it).interpreter }
            ?: PhpProjectConfigurationFacade.getInstance(defaults).interpreter
        return selected ?: PhpInterpretersManagerImpl.getInstance(project ?: defaults)
            .interpreters.filter { !it.isRemote }.singleOrNull()
    }

    fun inheritInterpreter(project: Project, source: PhpInterpreter?) {
        if (source == null) return
        val manager = PhpInterpretersManagerImpl.getInstance(project)
        val interpreter = manager.findInterpreterById(source.id) ?: source.clone().also {
            it.name = manager.getUniqueName(source.name)
            // The default project has no project-level interpreter registry.
            it.setIsProjectLevel(!project.isDefault)
            manager.addInterpreter(it)
        }
        val facade = PhpProjectConfigurationFacade.getInstance(project)
        facade.projectConfiguration.interpreterName = interpreter.name
        facade.fireStateChanged()
    }
    fun executable(project: Project?, explicit: String): String {
        if (explicit.isNotBlank()) return explicit
        val interpreter = selectedInterpreter(project)
            ?: error("No PHP interpreter configured. Select a local PHP executable in AWT Helper.")
        require(!interpreter.isRemote) { "AWT Helper supports local PHP interpreters only. Select a local executable." }
        return interpreter.pathToPhpExecutable ?: error("Configured PHP interpreter has no executable.")
    }
    fun arguments(project: Project?, explicit: String): List<String> {
        val exe = executable(project, explicit)
        val customIni = if (explicit.isBlank()) selectedInterpreter(project)?.customIni else null
        return if (customIni.isNullOrBlank()) listOf(exe) else listOf(exe, "-c", customIni)
    }
    fun capture(command: List<String>, directory: Path?, input: String = "", indicator: ProgressIndicator? = null, timeoutSeconds: Long = 60): String {
        val p = ProcessBuilder(command).apply { if (directory != null) directory(directory.toFile()); redirectErrorStream(true) }.start()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val future = executor.submit<String> {
                p.inputStream.use { stream ->
                    val result = StringBuilder(); val buffer = ByteArray(8192)
                    while (true) { val n = stream.read(buffer); if (n < 0) break; if (result.length < 1024 * 1024) result.append(String(buffer, 0, n, Charsets.UTF_8)) }
                    result.toString()
                }
            }
            p.outputStream.use { it.write(input.toByteArray(Charsets.UTF_8)) }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
            while (!p.waitFor(100, TimeUnit.MILLISECONDS)) {
                indicator?.checkCanceled()
                require(System.nanoTime() < deadline) { "PHP operation timed out." }
            }
            val out = future.get(5, TimeUnit.SECONDS)
            require(p.exitValue() == 0) { "PHP operation failed. Check interpreter configuration and required PHP extensions." }
            return out
        } finally { if (p.isAlive) p.destroyForcibly(); executor.shutdownNow() }
    }
    fun check(
        project: Project?, explicit: String, extensions: List<String>, framework: Boolean = false,
        indicator: ProgressIndicator? = null, minimumVersion: Int = if (framework) 80200 else 80000
    ) {
        val info = inspect(project, explicit, indicator)
        require(info.version >= minimumVersion) {
            "PHP ${minimumVersion / 10000}.${minimumVersion / 100 % 100}+ is required for this AWT operation."
        }
        val missing = extensions.filter { it.lowercase() !in info.extensions }
        require(missing.isEmpty()) { "Missing PHP extensions: ${missing.joinToString()}. Enable them for the selected CLI interpreter." }
        if ("readline" in extensions) require(info.readline) { "AWT CLI installer requires PHP readline support." }
    }

    internal data class InterpreterInfo(val version: Int, val extensions: Set<String>, val readline: Boolean)

    internal fun inspect(project: Project?, explicit: String, indicator: ProgressIndicator?): InterpreterInfo {
        val out = capture(arguments(project, explicit) + listOf("-r", "echo json_encode(['version'=>PHP_VERSION_ID,'extensions'=>get_loaded_extensions(),'readline'=>function_exists('readline')]);"), null, indicator = indicator)
        val info = com.google.gson.JsonParser.parseString(out.trim()).asJsonObject
        return InterpreterInfo(info["version"].asInt,
            info["extensions"].asJsonArray.map { it.asString.lowercase() }.toSet(), info["readline"].asBoolean)
    }
    fun sitePath(project: Project?, config: HelperConfig, indicator: ProgressIndicator?): String {
        val framework = Path.of(config.frameworkPath)
        val script = """
            require './awt_data/config/awt_db.php';
            try {
                ${'$'}sqlite = DB_TYPE === 'sqlite';
                if (${'$'}sqlite && !is_file(DB_NAME)) throw new RuntimeException('SQLite database file is missing.');
                ${'$'}driver = DB_TYPE === 'postgresql' ? 'pgsql' : DB_TYPE;
                ${'$'}dsn = ${'$'}sqlite ? 'sqlite:' . DB_NAME : ${'$'}driver . ':host=' . DB_HOSTNAME . ';dbname=' . DB_NAME;
                ${'$'}pdo = new PDO(${'$'}dsn, ${'$'}sqlite ? null : DB_USERNAME, ${'$'}sqlite ? null : DB_PASSWORD,
                    [PDO::ATTR_TIMEOUT => 5, PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION]);
                ${'$'}query = ${'$'}pdo->query("SELECT value FROM awt_setting WHERE package_id=1 AND name='Hostname Path'");
                echo json_encode(['path' => ${'$'}query->fetchColumn() ?: '/']);
            } catch (Throwable ${'$'}error) {
                echo json_encode(['error' => 'Cannot read the AWT website path. Check the database and the local PHP PDO driver.']);
            }
        """.trimIndent()
        val result = capture(arguments(project, config.phpExecutable) + listOf("-r", script), framework, indicator = indicator)
        val data = com.google.gson.JsonParser.parseString(result).asJsonObject
        require(!data.has("error")) { data["error"].asString }
        return data["path"].asString
    }
    fun install(project: Project?, config: HelperConfig, root: Path, installation: InstallationInput, indicator: ProgressIndicator) {
        installSqliteFramework(project, config, installation, indicator)
        config.websiteName = installation.website
        config.hostnamePath = installation.hostPath
        config.databaseHostname = null
        config.databasePort = null
        config.databaseName = null
        config.databaseUsername = null
        enableDevelopment(config, root)
    }

    internal fun installSqliteFramework(project: Project?, config: HelperConfig, installation: InstallationInput, indicator: ProgressIndicator? = null) {
        val input = Commands.installerInput(installation)
        val extensions = listOf("PDO", "pdo_sqlite", "readline", "dom", "fileinfo", "session", "curl", "zip", "openssl", "json", "ctype", "filter")
        check(project, config.phpExecutable, extensions, indicator = indicator, minimumVersion = 80300)
        val framework = Path.of(config.frameworkPath)
        validateFramework(framework, false)
        val command = arguments(project, config.phpExecutable) + "awt"
        val help = capture(command, framework, "help install\n", indicator)
        require(help.contains("type:\"sqlite\"")) { "This AWT release does not support SQLite installation. Choose a release with SQLite support." }
        val output = capture(command, framework, input, indicator, 300)
        require(output.contains("Installation completed.")) {
            "AWT CLI installation did not complete. Check that the framework directory is writable and PHP can use PDO SQLite."
        }
        validateFramework(framework, true)
    }
    fun enableDevelopment(config: HelperConfig, root: Path) {
        val secret = java.security.SecureRandom().let { random -> ByteArray(32).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) } }
        config.deploymentAddress = "http://${config.host}:${config.port}"
        config.remoteInstallPath = "/dev/install"
        configureDevelopment(config, root, secret)
    }
    fun configureDevelopment(config: HelperConfig, root: Path, secret: String) {
        require(secret.isNotBlank()) { "Development secret must not be empty for an installed framework." }
        val framework = Path.of(config.frameworkPath).toAbsolutePath().normalize()
        require(framework == root.resolve(".awt/framework").toAbsolutePath().normalize()) { "Development setup only modifies the framework downloaded into this project." }
        validateFramework(framework, true)
        val path = framework.resolve("awt_data/config/awt_config.php")
        var source = java.nio.file.Files.readString(path)
        for ((key, value) in mapOf("DEBUG" to "true", "REMOTE_INSTALL_FOR_DEVS" to "true", "DEV_SECRET" to phpString(secret))) {
            val pattern = Regex("const\\s+$key\\s*=\\s*[^;]+;")
            require(pattern.findAll(source).count() == 1) { "Unsupported AWT config: missing $key." }
            source = pattern.replace(source) { "const $key = $value;" }
        }
        if (!source.contains(Regex("(?:define\\(\\s*[\'\"]DEV[\'\"]|const\\s+DEV\\s*=)"))) source += "\n// Local development entry point: bootstrap/boot.php checks defined(DEV).\nif (!defined(\'DEV\')) define(\'DEV\', true);\n"
        writeAtomic(path, source)
        restrictSecrets(path)
        restrictSecrets(framework.resolve("awt_data/config/awt_db.php"))
        Secrets.set(root, "development", secret)
        ProjectFiles.writeBuildEnvironment(root, config, secret)
    }
}

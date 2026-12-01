package com.awt.helper

import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.ListSelectionModel
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.DefaultTableModel

class ValidatePackageAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val root = event.project?.basePath?.let(Path::of)
        event.presentation.isEnabledAndVisible = root != null &&
            Files.isRegularFile(root.resolve(".awt/helper/helper.json"))
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val root = project.rootPath()
        object : Task.Backgroundable(project, "Validate AWT package", true) {
            private var findings = emptyList<PackageFinding>()

            override fun run(indicator: ProgressIndicator) {
                val config = HelperConfig.read(root) ?: error("This project has no AWT Helper configuration.")
                val manifest = config.packageDirectory(root).resolve("manifest.json")
                val openText = ReadAction.compute<String?, RuntimeException> {
                    val file = LocalFileSystem.getInstance().findFileByNioFile(manifest) ?: return@compute null
                    FileDocumentManager.getInstance().getCachedDocument(file)?.text
                }
                findings = validatePackage(root, config, openText, indicator::checkCanceled) {
                    Php.inspect(project, config.phpExecutable, indicator)
                }
                indicator.checkCanceled()
            }

            override fun onSuccess() {
                if (project.isDisposed) return
                if (findings.isEmpty()) notify(project, "AWT package validation passed.", false)
                else PackageValidationDialog(project, root, findings).show()
            }

            override fun onThrowable(error: Throwable) {
                notify(project, error.message ?: "Cannot validate the AWT package.")
            }
        }.queue()
    }
}

internal data class PackageFinding(
    val message: String,
    val file: Path? = null,
    val field: String? = null,
    val settings: Boolean = false,
    val warning: Boolean = false
)

internal fun validatePackage(
    root: Path,
    config: HelperConfig,
    openManifestText: String? = null,
    check: () -> Unit = {},
    phpInfo: () -> Php.InterpreterInfo
): List<PackageFinding> = buildList {
    val directory = config.packageDirectory(root)
    val manifestFile = directory.resolve("manifest.json")
    val mainFile = directory.resolve("main.php")
    val buildFile = root.resolve("build/runtime/run.php")
    val buildConfig = root.resolve("build/dev_env.json")
    val frameworkVersion = try {
        config.targetFrameworkVersion()
    } catch (_: Exception) {
        null
    }
    if (!Files.isRegularFile(mainFile)) add(PackageFinding("The package is missing main.php.", mainFile))
    if (!Files.isRegularFile(buildFile)) add(PackageFinding("The AWT build runtime is missing.", buildFile))
    if (!Files.isRegularFile(buildConfig)) add(PackageFinding("The AWT build configuration is missing.", buildConfig))
    if (config.mode != FrameworkMode.BUILD_ONLY) {
        try {
            require(config.frameworkPath.isNotBlank()) { "Select an AWT framework directory." }
            validateFramework(Path.of(config.frameworkPath), config.mode.canServe)
            if (frameworkVersion == null) {
                add(PackageFinding("Could not determine the configured AWT version.", settings = true, warning = true))
            }
        } catch (e: Exception) {
            add(PackageFinding(e.message ?: "The AWT framework directory is invalid.", settings = true))
        }
    }

    if (!Files.isRegularFile(manifestFile)) {
        add(PackageFinding("The package is missing manifest.json.", manifestFile))
    } else {
        val manifest = try {
            Manifest.read(openManifestText ?: Files.readString(manifestFile))
        } catch (e: Exception) {
            add(PackageFinding(e.message ?: "Cannot read the package manifest.", manifestFile))
            null
        }
        if (manifest != null) {
            if (manifest.name != config.packageName) {
                add(PackageFinding("The manifest name must match the configured package directory.", manifestFile, "name"))
            }
            val minimum = manifest.minimum_awt_version
            val maximum = manifest.maximum_awt_version
            if (maximum != null && compareAwtVersions(maximum, minimum) < 0) {
                add(PackageFinding("Maximum AWT version $maximum is below minimum AWT version $minimum.",
                    manifestFile, "maximum_awt_version"))
            } else if (frameworkVersion != null) {
                if (compareAwtVersions(frameworkVersion, minimum) < 0) {
                    add(PackageFinding("Configured AWT $frameworkVersion is below the minimum $minimum.",
                        manifestFile, "minimum_awt_version"))
                }
                if (maximum != null && compareAwtVersions(frameworkVersion, maximum) > 0) {
                    add(PackageFinding("Configured AWT $frameworkVersion is above the maximum $maximum.",
                        manifestFile, "maximum_awt_version"))
                }
            }
            for ((field, image) in listOf("icon" to manifest.icon, "preview_image" to manifest.preview_image)) {
                if (image.isNullOrBlank()) continue
                val problem = checkPackageImage(directory, image, check)
                if (problem != null) add(PackageFinding(problem, manifestFile, field))
            }
            for (dependency in manifest.dependencies) {
                try {
                    DependencyLibraries.validateDownload(dependency)
                } catch (e: Exception) {
                    add(PackageFinding("Check the download URL for dependency ${dependency.name}.", manifestFile, "dependencies"))
                }
            }
        }
    }

    try {
        val info = phpInfo()
        val minimum = if (config.mode.canServe) 80200 else 80000
        if (info.version < minimum) {
            add(PackageFinding("Select a PHP ${minimum / 10000}.${minimum / 100 % 100}+ interpreter for this project.", settings = true))
        }
        val extensions = mutableMapOf("zip" to "build packages", "curl" to "deploy packages")
        if (config.mode.canServe) {
            extensions["pdo"] = "serve the framework"
            val database = runCatching {
                val path = Path.of(config.frameworkPath).resolve("awt_data/config/awt_db.php")
                Regex("""\bconst\s+DB_TYPE\s*=\s*(['"])([^'"]+)\1\s*;""")
                    .find(Files.readString(path))?.groupValues?.get(2)
            }.getOrNull()
            val driver = when (database) {
                "sqlite" -> "pdo_sqlite"
                "mysql" -> "pdo_mysql"
                "pgsql", "postgresql" -> "pdo_pgsql"
                else -> null
            }
            if (driver != null) extensions[driver] = "connect to the framework database"
        }
        for ((extension, purpose) in extensions) {
            if (extension !in info.extensions) {
                add(PackageFinding("Enable PHP $extension to $purpose.", settings = true, warning = extension == "curl"))
            }
        }
    } catch (e: ProcessCanceledException) {
        throw e
    } catch (e: Exception) {
        add(PackageFinding(e.message ?: "Cannot run the selected PHP interpreter.", settings = true))
    }
}

private fun checkPackageImage(directory: Path, image: String, check: () -> Unit): String? {
    val portable = image.replace('\\', '/')
    val missing = "Image '$image' could not be found inside the package."
    if (portable.startsWith('/') || ':' in portable) return missing
    return try {
        val data = directory.resolve("data")
        val realDirectory = directory.toRealPath()
        fun isPackageFile(file: Path): Boolean =
            file.startsWith(directory) && Files.isRegularFile(file) && file.toRealPath().startsWith(realDirectory)

        if (isPackageFile(directory.resolve(portable).normalize()) ||
            isPackageFile(data.resolve(portable).normalize())
        ) return null
        if ('/' in portable || !Files.isDirectory(data)) return missing
        val matches = Files.walk(data).use { paths ->
            paths.filter {
                check()
                it.fileName.toString() == portable && isPackageFile(it)
            }.limit(2).count()
        }
        when (matches) {
            0L -> missing
            1L -> null
            else -> "Image '$image' is ambiguous. Use its path relative to the package data directory."
        }
    } catch (e: ProcessCanceledException) {
        throw e
    } catch (_: Exception) {
        missing
    }
}

private class PackageValidationDialog(
    private val project: Project,
    private val root: Path,
    private val findings: List<PackageFinding>
) : DialogWrapper(project) {
    private val model = object : DefaultTableModel(
        findings.map { finding ->
            val location = if (finding.settings) "AWT Helper settings" else finding.file?.let {
                if (it.startsWith(root)) root.relativize(it).toString() else it.toString()
            }.orEmpty()
            arrayOf(if (finding.warning) "Warning" else "Error", finding.message, location)
        }.toTypedArray(), arrayOf("Severity", "Finding", "Location")
    ) {
        override fun isCellEditable(row: Int, column: Int) = false
    }
    private val table = JBTable(model).apply {
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        preferredScrollableViewportSize = JBUI.size(820, 230)
        columnModel.getColumn(0).maxWidth = JBUI.scale(90)
        columnModel.getColumn(1).preferredWidth = JBUI.scale(520)
        columnModel.getColumn(2).preferredWidth = JBUI.scale(205)
        setDefaultRenderer(Any::class.java, DefaultTableCellRenderer().apply {
            putClientProperty("html.disable", true)
        })
        setRowSelectionInterval(0, 0)
    }

    init {
        title = "AWT Package Validation"
        setOKButtonText("Open Location")
        setCancelButtonText("Close")
        init()
    }

    override fun createCenterPanel(): JComponent = panel {
        row { scrollCell(table).align(Align.FILL) }.resizableRow()
    }

    override fun doOKAction() {
        val finding = findings.getOrNull(table.selectedRow) ?: return
        super.doOKAction()
        if (finding.settings) {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, AwtSettings::class.java)
            return
        }
        val file = finding.file ?: return
        val fs = LocalFileSystem.getInstance()
        val target = generateSequence(file, Path::getParent).firstOrNull(Files::exists) ?: return
        val virtualFile = fs.refreshAndFindFileByNioFile(target) ?: return
        if (virtualFile.isDirectory) {
            ProjectView.getInstance(project).select(null, virtualFile, true)
            return
        }
        val document = finding.field?.let { FileDocumentManager.getInstance().getDocument(virtualFile) }
        val offset = finding.field?.let { document?.text?.indexOf("\"$it\"") }?.coerceAtLeast(0) ?: 0
        OpenFileDescriptor(project, virtualFile, offset).navigate(true)
    }
}

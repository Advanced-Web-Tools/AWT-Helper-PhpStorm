package com.awt.helper

import com.google.gson.JsonParser
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.ui.components.JBList
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.ListSelectionModel

class UpdateDependenciesAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(event: AnActionEvent) {
        val root = event.project?.basePath?.let(Path::of)
        event.presentation.isEnabledAndVisible = root != null &&
            Files.isRegularFile(root.resolve(".awt/helper/helper.json"))
    }

    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val root = project.rootPath()
        try {
            val config = HelperConfig.read(root) ?: error("This project has no AWT Helper configuration.")
            val path = config.packageDirectory(root).resolve("manifest.json")
            val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
                ?: error("Cannot find the package manifest.")
            val documents = FileDocumentManager.getInstance()
            val document = documents.getCachedDocument(file)
            if (document != null) documents.saveDocument(document)
            require(!documents.isFileModified(file)) { "Save manifest.json before updating a dependency." }

            val original = Files.readString(path)
            val manifest = Manifest.read(original)
            if (manifest.dependencies.isEmpty()) {
                notify(project, "The package manifest has no dependencies to update.", false)
                return
            }
            val current = DependencySelectionDialog(project, manifest.dependencies).choose() ?: return
            val target = config.targetFrameworkVersion() ?: manifest.minimum_awt_version
            val release = MarketplacePicker(project, null, target, emptySet(), currentDependency = current)
                .choose() ?: return
            val updated = replaceDependency(original, release)

            object : Task.Backgroundable(project, "Update AWT dependency ${current.name}", true) {
                override fun run(indicator: ProgressIndicator) {
                    DependencyLibraries.update(root, release, { indicator.checkCanceled() }, { indicator.text = it }) {
                        var result: Result<Unit>? = null
                        ApplicationManager.getApplication().invokeAndWait({
                            result = runCatching {
                                indicator.checkCanceled()
                                require(!project.isDisposed && !documents.isFileModified(file) &&
                                    Files.readString(path) == original && HelperConfig.read(root)?.packageName == config.packageName
                                ) { "The package manifest or project changed. Reopen the updater to try again." }
                                require(Files.isWritable(path) && !Files.isSymbolicLink(path)) {
                                    "The package manifest must be a writable regular file."
                                }
                                writeAtomic(path, updated)
                            }
                        }, ModalityState.any())
                        checkNotNull(result).getOrThrow()
                    }
                    val refresh = runCatching {
                        VfsUtil.markDirtyAndRefresh(false, true, true, path.toFile(),
                            root.resolve(".awt/dependencies").resolve(release.name).toFile())
                    }
                    ApplicationManager.getApplication().invokeLater {
                        if (project.isDisposed) return@invokeLater
                        runCatching {
                            refresh.getOrThrow()
                            Integration.sync(project, HelperConfig.read(root) ?: config)
                            notify(project, "Updated ${release.name} to ${release.version}.", false)
                        }.onFailure {
                            notify(project, "Updated ${release.name}, but PHP library integration failed. ${it.message.orEmpty()}")
                        }
                    }
                }

                override fun onThrowable(error: Throwable) {
                    notify(project, error.message ?: "Cannot update ${release.name}.")
                }
            }.queue()
        } catch (e: Exception) {
            notify(project, e.message ?: "Cannot open the AWT dependency updater.")
        }
    }
}

internal fun replaceDependency(source: String, replacement: Dependency): String {
    val manifest = JsonParser.parseString(source).asJsonObject
    val entry = manifest.getAsJsonArray("dependencies").single { it.asJsonObject["name"].asString == replacement.name }
        .asJsonObject
    entry.addProperty("version", replacement.version)
    entry.addProperty("url", replacement.url)
    val updated = json.toJson(manifest)
    Manifest.read(updated)
    val newline = if ("\r\n" in source) "\r\n" else "\n"
    return updated.replace("\n", newline) + if (source.endsWith('\n')) newline else ""
}

private class DependencySelectionDialog(project: Project, private val dependencies: List<Dependency>) : DialogWrapper(project) {
    private val list = JBList(dependencies.map { "${it.name} (${it.version})" }).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        putClientProperty("html.disable", true)
        selectedIndex = 0
    }

    init {
        title = "Update AWT Dependency"
        setOKButtonText("Find Marketplace Releases")
        init()
    }

    fun choose(): Dependency? = if (showAndGet()) dependencies.getOrNull(list.selectedIndex) else null

    override fun getPreferredFocusedComponent(): JComponent = list

    override fun createCenterPanel(): JComponent = panel {
        row { scrollCell(list).align(Align.FILL).applyToComponent { preferredSize = JBUI.size(420, 180) } }.resizableRow()
    }
}

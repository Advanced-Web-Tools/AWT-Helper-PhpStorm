package com.awt.helper

import com.intellij.platform.*
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.ide.DataManager
import com.jetbrains.php.config.interpreters.PhpInterpreter
import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.ui.*
import com.intellij.openapi.progress.*
import com.intellij.openapi.application.ApplicationManager
import com.intellij.ide.util.projectWizard.SettingsStep
import com.intellij.notification.NotificationType
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.*
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.update.UiNotifyConnector
import java.awt.CardLayout
import java.awt.Window
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import java.nio.file.*
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping

private const val FRAMEWORK_REPO = "Advanced-Web-Tools-Framework"
private const val TEMPLATE_REPO = "TemplatePackage"
private const val BUILD_REPO = "Package_Build_Enviornment"
data class WizardInput(
    val source: PackageSource,
    val config: HelperConfig,
    val frameworkArchive: Path?,
    val installation: InstallationInput?,
    val interpreter: PhpInterpreter? = null
)
class AwtProjectGenerator : DirectoryProjectGeneratorBase<WizardInput>() {
    override fun getName() = "AWT Package"
    override fun getDescription() = "Create or import a package with the published AWT build environment"
    override fun getLogo() = AwtIcons.project
    override fun createPeer(): ProjectGeneratorPeer<WizardInput> = AwtWizardPeer()
    override fun generateProject(project: Project, baseDir: VirtualFile, settings: WizardInput, module: Module) {
        Php.inheritInterpreter(project, settings.interpreter)
        val root = Path.of(baseDir.path)
        val template = settings.source as? PackageSource.Template
        val operation = if (template == null) "Import AWT package" else "Create AWT package"
        object : Task.Backgroundable(project, operation, true) {
            override fun run(indicator: ProgressIndicator) {
                var stage: Path? = null
                val created = mutableListOf<Path>()
                val dependencyFailures = mutableListOf<String>()
                val check = { indicator.checkCanceled() }
                val progress = { message: String -> indicator.text = message }
                try {
                    val temp = Files.createTempDirectory(root.parent, ".awt-create-")
                    stage = temp
                    val content = temp.resolve("project")
                    val importedManifest = if (template == null) {
                        progress(if (settings.source is PackageSource.Repository) "Cloning Git repository" else "Copying local project")
                        ProjectImport.stage(settings.source, project, content, root, check)
                        ProjectImport.arrangePackage(content, check)
                    } else {
                        Files.createDirectory(content)
                        null
                    }

                    progress("Resolving the published build environment")
                    val client = ReleaseClient(check, progress)
                    val build = ReleaseClient.select(client.list(BUILD_REPO), "Latest")
                    val buildZip = temp.resolve("build.zip")
                    client.download(build, "build_env.zip", buildZip)
                    settings.config.buildVersion = build.version
                    if (settings.frameworkArchive != null) settings.config.frameworkPath = root.resolve(".awt/framework").toString()
                    Php.check(project, settings.config.phpExecutable, listOf("zip"), settings.config.mode.canServe, indicator)

                    if (template != null) {
                        progress("Resolving the published package template")
                        val release = ReleaseClient.select(client.list(TEMPLATE_REPO), "Latest")
                        val archive = temp.resolve("template.zip")
                        client.download(release, "template.zip", archive)
                        settings.config.templateVersion = release.version
                        ProjectFiles.prepare(content, template.manifest, settings.config, archive, buildZip,
                            settings.frameworkArchive, template.images, check)
                        DependencyLibraries.download(content, template.manifest.dependencies, check, progress) { dependency, failure ->
                            val reason = StringUtil.escapeXmlEntities(failure.message ?: "download failed")
                            dependencyFailures.add("${dependency.name} ($reason)")
                        }
                    } else {
                        progress("Installing the package build environment")
                        ProjectFiles.prepareImport(content, requireNotNull(importedManifest), settings.config,
                            buildZip, settings.frameworkArchive, check)
                    }

                    val entries = Files.list(content).use { it.toList() }
                    entries.forEach {
                        require(!Files.exists(root.resolve(it.fileName), LinkOption.NOFOLLOW_LINKS)) {
                            "The project destination already contains ${it.fileName}. Choose a new project directory."
                        }
                    }
                    for (entry in entries) {
                        check()
                        val destination = root.resolve(entry.fileName)
                        Files.move(entry, destination)
                        created.add(destination)
                    }
                    if(settings.config.mode == FrameworkMode.INSTALLED) {
                        indicator.text = "Installing the AWT framework with SQLite"
                        Php.install(project,settings.config,root,settings.installation ?: error("Installation settings are missing."),indicator)
                    } else if (settings.config.mode != FrameworkMode.BUILD_ONLY) {
                        validateFramework(Path.of(settings.config.frameworkPath),settings.config.mode.canServe)
                    }
                    indicator.checkCanceled()
                    settings.config.save(root)
                    ApplicationManager.getApplication().invokeLater {
                        if(!project.isDisposed) runCatching {
                            baseDir.refresh(false,true)
                            if (Files.isDirectory(root.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) {
                                val vcsManager = ProjectLevelVcsManager.getInstance(project)
                                vcsManager.directoryMappings = vcsManager.directoryMappings.filterNot { it.isDefaultMapping } +
                                    VcsDirectoryMapping.createDefault("Git")
                            }
                            Integration.sync(project,settings.config)
                            val result = if (template == null) "imported" else "created"
                            if (dependencyFailures.isEmpty()) {
                                notify(project, "AWT package $result. AWT Build and AWT Build & Deploy are available in Run Configurations.", false)
                            } else {
                                notify(project, "AWT package created. Could not download ${dependencyFailures.joinToString(", ")}. " +
                                    "The manifest keeps these dependencies. Use AWT: Reload Dependencies to retry.", NotificationType.WARNING)
                            }
                        }.onFailure { notify(project,it.message ?: "Project files were created, but IDE integration failed. Open Settings → AWT Helper and apply settings.") }
                    }
                } catch(e: ProcessCanceledException) {
                    created.asReversed().forEach(Archives::deleteTree)
                    if(created.any { it.fileName.toString() == ".awt" }) Secrets.set(root,"development","")
                    throw e
                } catch(e: Exception) {
                    created.asReversed().forEach(Archives::deleteTree)
                    if(created.any { it.fileName.toString() == ".awt" }) Secrets.set(root,"development","")
                    notify(project,e.message ?: "AWT project setup failed. Check your network connection and PHP interpreter.")
                } finally {
                    stage?.let(Archives::deleteTree)
                    settings.frameworkArchive?.parent?.let(Archives::deleteTree)
                }
            }
        }.queue()
    }
}
class AwtWizardPeer(private var contextProject: Project? = null) : ProjectGeneratorPeer<WizardInput> {
    private enum class SourceType(val label: String) {
        TEMPLATE("New package from template"), LOCAL("Import local project"), GIT("Import from Git")
    }

    private val sourceType = ComboBox(SourceType.entries.toTypedArray()).apply {
        renderer = SimpleListCellRenderer.create("") { it.label }
    }
    private val sourceCards = JPanel(CardLayout())
    private val localDirectory = browseField(true, "Existing AWT project directory", contextProject)
    private val remote = JBTextField()
    private val manifest = ManifestForm(contextProject)
    private val buildOnly = JBRadioButton("Build only")
    private val installation = InstallationForm()
    private val php = browseField(false,"Local PHP executable")
    private val interpreterHint = JBLabel("Empty: use the configured PhpStorm interpreter.")
    private val existing = JBRadioButton("Use existing AWT installation", true)
    private val download = JBRadioButton("Download AWT")
    private val path = browseField(true,"Existing AWT installation")
    private val versions = ComboBox(arrayOf("Latest"))
    private val downloadButton = JButton("Download")
    private val refreshButton = JButton("Reload releases")
    private val install = JBRadioButton("Install framework", true)
    private val reference = JBRadioButton("Use as reference")
    private val next = JButton("Next")
    private val back = JButton("Back")
    private val status = JBLabel(" ")
    private val heading = JBLabel("1. Package source")
    private val cards = JPanel(CardLayout())
    private val frameworkCard = JPanel(CardLayout())
    private val panel: JComponent
    private var location: TextFieldWithBrowseButton? = null
    private var validationCallback: Runnable? = null
    private val listeners = mutableListOf<ProjectGeneratorPeer.SettingsListener>()
    private var step = 0
    @Volatile private var busy = false
    private var loadingReleases = false
    private var releases = emptyList<ReleaseClient.Release>()
    private var downloaded: Path? = null
    private var downloadedVersion: String? = null
    private var downloadedSelection: String? = null
    private var loadError: String? = null
    private var handedOff = false
    private var closed = false
    private var ownerWindow: Window? = null
    init {
        sourceCards.add(manifest.panel, SourceType.TEMPLATE.name)
        sourceCards.add(panel {
            row("Source directory:") {
                cell(localDirectory).align(AlignX.FILL)
                    .comment("Choose a directory containing one AWT package. Use a separate destination in the Location field.")
            }
        }, SourceType.LOCAL.name)
        sourceCards.add(panel {
            row("Git clone URL:") {
                cell(remote).align(AlignX.FILL)
                    .comment("HTTPS or SSH. PhpStorm handles authentication for private repositories.")
            }
        }, SourceType.GIT.name)
        val sourcePanel = panel {
            row("Project source:") { cell(sourceType) }
            row { cell(sourceCards).align(Align.FILL) }.resizableRow()
        }
        frameworkCard.add(panel {
            row { comment("You can configure a framework later in Settings → AWT Helper.") }
        }, "buildOnly")
        frameworkCard.add(panel {
            row("Framework directory:") {
                cell(path).align(AlignX.FILL)
                    .comment("Uses the framework and its current configuration in place.")
            }
        }, "existing")
        frameworkCard.add(panel {
            row("Framework release:") {
                cell(versions)
                cell(downloadButton)
                cell(refreshButton)
            }
            buttonsGroup {
                row("After download:") {
                    cell(install)
                    cell(reference)
                }.rowComment("Reference mode indexes framework classes and runs builds. " +
                    "Install mode creates a local development installation.")
            }
        }, "download")
        lateinit var buildOnlyRow: Row
        val framework = panel {
            buttonsGroup {
                row { cell(existing) }
                row { cell(download) }
                buildOnlyRow = row { cell(buildOnly) }.visible(false)
            }
            row { cell(frameworkCard).align(Align.FILL) }.resizableRow()
            row("PHP interpreter:") { cell(php).align(AlignX.FILL) }
            row { cell(interpreterHint).align(AlignX.FILL) }
        }
        cards.add(sourcePanel, "0")
        cards.add(framework, "1")
        cards.add(installation.panel, "2")
        panel = panel {
            row { cell(heading).bold() }
            row { cell(cards).align(Align.FILL) }.resizableRow()
            row { cell(status).align(AlignX.FILL) }
            row {
                cell(back).resizableColumn().align(AlignX.RIGHT)
                cell(next)
            }
        }.apply {
            preferredSize = JBUI.size(680, 540)
            border = JBUI.Borders.empty(8)
        }
        panel.addHierarchyListener {
            val owner=SwingUtilities.getWindowAncestor(panel)
            if(owner != null && ownerWindow == null) {
                ownerWindow=owner
                owner.addWindowListener(object : java.awt.event.WindowAdapter() {
                    override fun windowClosed(e: java.awt.event.WindowEvent) {
                        closed=true
                        if(!handedOff) downloaded?.parent?.let(Archives::deleteTree)
                    }
                })
            }
        }
        sourceType.addActionListener {
            val selected = sourceType.selectedItem as SourceType
            (sourceCards.layout as CardLayout).show(sourceCards, selected.name)
            val importing = selected != SourceType.TEMPLATE
            buildOnlyRow.visible(importing)
            if (importing) buildOnly.isSelected = true else existing.isSelected = true
            switchMode()
        }
        buildOnly.addActionListener { switchMode() }
        existing.addActionListener { switchMode() }
        download.addActionListener { switchMode(); loadReleases() }
        val sourceListener = object : com.intellij.ui.DocumentAdapter() {
            override fun textChanged(e: javax.swing.event.DocumentEvent) = changed()
        }
        localDirectory.textField.document.addDocumentListener(sourceListener)
        remote.document.addDocumentListener(sourceListener)
        install.addActionListener { changed() }; reference.addActionListener { changed() }
        versions.addActionListener { changed() }
        path.textField.document.addDocumentListener(object : com.intellij.ui.DocumentAdapter() { override fun textChanged(e: javax.swing.event.DocumentEvent) = changed() })
        php.textField.document.addDocumentListener(object : com.intellij.ui.DocumentAdapter() { override fun textChanged(e: javax.swing.event.DocumentEvent) = changed() })
        manifest.listen { changed() }
        installation.listen { changed() }
        back.addActionListener { step--; showStep() }
        next.addActionListener {
            try {
                if(step == 0) { readSource(); step=1 }
                else if(step == 1) { frameworkSettings(); step=2 }
                showStep()
            } catch(e: Exception) { status.text=e.message ?: "Invalid settings" }
        }
        downloadButton.addActionListener { downloadFramework() }
        refreshButton.addActionListener { loadReleases(refresh = true) }
        showStep()
        UiNotifyConnector.doWhenFirstShown(manifest.panel) { loadReleases() }
    }
    private fun switchMode() {
        val card = when {
            buildOnly.isSelected -> "buildOnly"
            existing.isSelected -> "existing"
            else -> "download"
        }
        (frameworkCard.layout as CardLayout).show(frameworkCard, card)
        changed()
    }

    private fun readSource(includeImages: Boolean = false): PackageSource = when (sourceType.selectedItem as SourceType) {
        SourceType.TEMPLATE -> PackageSource.Template(manifest.read(), if (includeImages) manifest.selectedImages() else PackageImages())
        SourceType.LOCAL -> {
            require(localDirectory.text.isNotBlank()) { "Select the existing AWT project directory." }
            val source = Path.of(localDirectory.text.trim())
            require(Files.isDirectory(source)) { "Select an existing directory." }
            location?.text?.takeIf { it.isNotBlank() }?.let { value ->
                val target = Path.of(value).toAbsolutePath().normalize()
                require(!target.startsWith(source.toAbsolutePath().normalize())) {
                    "Choose a project location outside the source directory."
                }
            }
            PackageSource.Local(source)
        }
        SourceType.GIT -> PackageSource.Repository(ProjectImport.validateRemote(remote.text.trim()))
    }
    private fun showStep() {
        (cards.layout as CardLayout).show(cards,step.toString())
        heading.text=listOf("1. Package source","2. Framework","3. Install framework")[step]
        changed()
    }
    private fun changed() {
        next.text = if (step == 0) "Next: Framework" else "Next: Installation"
        interpreterHint.text = runCatching { Php.executable(sourceProject(), "") }.fold(
            { "Empty: use PhpStorm interpreter ($it)." },
            { "Choose a local PHP executable or configure an interpreter in PhpStorm." }
        )
        back.isEnabled=step > 0 && !busy
        next.isVisible=step == 0 || step == 1 && download.isSelected && install.isSelected
        next.isEnabled=!busy && runCatching { if(step==0) readSource() else frameworkSettings() }.isSuccess
        refreshButton.isEnabled = !busy && !loadingReleases
        downloadButton.isEnabled = !busy && !loadingReleases && releases.isNotEmpty()
        val validation=validate()
        status.text=validation?.message ?: if(busy) "Working…" else downloadedVersion?.let { "Downloaded framework $it" } ?: " "
        listeners.forEach { it.stateChanged(validation == null) }
        validationCallback?.run()
    }
    private fun loadReleases(refresh: Boolean = false) {
        if (closed || busy || loadingReleases || (!refresh && releases.isNotEmpty())) return
        loadingReleases = true
        changed()
        object : Task.Backgroundable(null, "Load AWT releases", true) {
            private var result = emptyList<ReleaseClient.Release>()

            override fun run(indicator: ProgressIndicator) {
                result = ReleaseClient(indicator::checkCanceled).list(FRAMEWORK_REPO)
            }

            override fun onSuccess() {
                if (closed) return
                releases = result
                loadError = null
                val releaseTags = releases.map { it.version }
                val selection = versions.selectedItem
                versions.model = DefaultComboBoxModel((listOf("Latest") + releaseTags).toTypedArray()).apply {
                    if (selection in releaseTags) selectedItem = selection
                }
                manifest.setFrameworkVersions(releaseTags)
            }

            override fun onThrowable(error: Throwable) {
                loadError = error.message ?: "Cannot load releases."
            }

            override fun onFinished() {
                loadingReleases = false
                if (!closed) changed()
            }
        }.queue()
    }
    private fun downloadFramework() {
        if(releases.isEmpty()) { loadReleases(); return }
        val selection=versions.selectedItem as String
        val release=ReleaseClient.select(releases,selection)
        busy=true; changed()
        object : Task.Backgroundable(null,"Download AWT ${release.version}",true) {
            private var archive: Path?=null
            override fun run(indicator: ProgressIndicator) {
                val temp=Files.createTempDirectory("awt-framework-")
                try {
                    val file=temp.resolve("framework.zip")
                    ReleaseClient({indicator.checkCanceled(); if(closed) throw ProcessCanceledException()},{indicator.text=it}).download(release,"Advanced-Web-Tools-Framework.zip",file)
                    // Validate downloaded payload before enabling Create.
                    val check=temp.resolve("validation")
                    Archives.extract(file,check,"awt") { indicator.checkCanceled() }
                    validateFramework(check,false); Archives.deleteTree(check)
                    archive=file; loadError=null
                } catch(e: ProcessCanceledException) { Archives.deleteTree(temp); throw e }
                catch(e: Exception) { Archives.deleteTree(temp); loadError=e.message ?: "Download failed." }
            }
            override fun onFinished() {
                if(closed && !handedOff) { archive?.parent?.let(Archives::deleteTree); busy=false; return }
                archive?.let { downloaded?.parent?.let(Archives::deleteTree); downloaded=it; downloadedVersion=release.version; downloadedSelection=selection }
                busy=false; changed()
            }
        }.queue()
    }
    private fun frameworkSettings(): HelperConfig {
        val mode = when {
            buildOnly.isSelected -> FrameworkMode.BUILD_ONLY
            existing.isSelected -> FrameworkMode.EXISTING
            reference.isSelected -> FrameworkMode.REFERENCE
            else -> FrameworkMode.INSTALLED
        }
        if (mode == FrameworkMode.EXISTING) validateFramework(Path.of(path.text), true)
        if (download.isSelected) {
            require(downloaded != null && Files.isRegularFile(downloaded)) { loadError ?: "Select a release and click Download." }
            require(downloadedSelection == versions.selectedItem) { "Click Download for the selected version." }
        }
        Php.executable(sourceProject(), php.text.trim())
        return HelperConfig(
            frameworkPath = if (existing.isSelected) path.text.trim() else "",
            mode = mode,
            phpExecutable = php.text.trim(),
            frameworkVersion = if (download.isSelected) downloadedVersion else null
        )
    }
    override fun getComponent(locationField: TextFieldWithBrowseButton, checkValid: Runnable): JComponent {
        location = locationField
        validationCallback = checkValid
        return panel
    }
    override fun getComponent(): JComponent = panel
    private fun sourceProject(): Project? = contextProject
        ?: CommonDataKeys.PROJECT.getData(DataManager.getInstance().getDataContext(panel))
        ?: ProjectManager.getInstance().openProjects.filter { !it.isDisposed }.singleOrNull()

    override fun buildUI(settingsStep: SettingsStep) {
        contextProject = settingsStep.context.project
        settingsStep.addSettingsComponent(panel)
        changed()
    }
    override fun getSettings(): WizardInput {
        val result = WizardInput(
            readSource(includeImages = true), frameworkSettings(), if (download.isSelected) downloaded else null,
            if (download.isSelected && install.isSelected) installation.read() else null,
            if (php.text.isBlank()) Php.selectedInterpreter(sourceProject()) else null
        )
        handedOff=true
        if(!download.isSelected) downloaded?.parent?.let(Archives::deleteTree)
        return result
    }
    override fun validate(): ValidationInfo? = try {
        require(!busy) { "Background operation is running." }
        readSource()
        require(step > 0) { "Choose a package source and click Next." }
        val c=frameworkSettings()
        if(c.mode==FrameworkMode.INSTALLED) { require(step==2) { "Click Next to configure installation." }; installation.read() }
        null
    } catch(e: Exception) { ValidationInfo(e.message ?: "Invalid AWT project settings.") }
    override fun isBackgroundJobRunning() = busy
    override fun addSettingsListener(listener: ProjectGeneratorPeer.SettingsListener) { listeners.add(listener) }
}

package com.awt.helper

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.table.DefaultTableCellRenderer
import javax.swing.table.DefaultTableModel

internal class MarketplacePicker(
    private val project: Project?,
    anchor: JComponent?,
    defaultVersion: String,
    private val unavailableNames: Set<String>,
    private val client: MarketplaceClient = MarketplaceClient(),
    private val currentDependency: Dependency? = null
) : DialogWrapper(project, anchor, true, IdeModalityType.IDE) {
    private val query = JBTextField(currentDependency?.name.orEmpty(), 24)
    private val targetVersion = defaultVersion.takeIf(Manifest.VERSION::matches)
    private val awtVersion = JBTextField(defaultVersion.takeIf(MarketplaceClient::supportsFilter).orEmpty(), 8)
    private val search = JButton("Search")
    private val back = JButton("Back to packages")
    private val previousPage = JButton("Previous")
    private val nextPage = JButton("Next")
    private val status = JBLabel(" ")
    private val tableModel = object : DefaultTableModel() {
        override fun isCellEditable(row: Int, column: Int) = false
    }
    private val table = JBTable(tableModel).apply {
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        preferredScrollableViewportSize = JBUI.size(680, 280)
        setDefaultRenderer(Any::class.java, DefaultTableCellRenderer().apply {
            putClientProperty("html.disable", true)
        })
        emptyText.text = "No Marketplace packages found"
    }
    private var activeQuery = ""
    private var activeVersion = ""
    private var packages: MarketplaceClient.Page<MarketplaceClient.Storefront>? = null
    private var releases: MarketplaceClient.Page<MarketplaceClient.Release>? = null
    private var storefront: MarketplaceClient.Storefront? = null
    private var dependency: Dependency? = null

    init {
        title = currentDependency?.let { "Update ${it.name} from Marketplace" } ?: "Find Marketplace Dependency"
        search.addActionListener { searchPackages() }
        query.addActionListener { searchPackages() }
        awtVersion.addActionListener { searchPackages() }
        back.addActionListener { showPackages() }
        previousPage.addActionListener { changePage(-1) }
        nextPage.addActionListener { changePage(1) }
        table.selectionModel.addListSelectionListener { updateSelection() }
        status.putClientProperty("html.disable", true)
        init()
        showPackages()
    }

    fun choose(): Dependency? {
        SwingUtilities.invokeLater {
            if (!table.isShowing) return@invokeLater
            val knownPackage = currentDependency?.let(client::storefrontFor)
            if (knownPackage == null) {
                searchPackages()
            } else {
                activeVersion = awtVersion.text.trim()
                val page = request { client.versions(knownPackage.id, activeVersion, 1, it) }
                if (page != null) showReleases(knownPackage, page)
            }
        }
        return if (showAndGet()) dependency else null
    }

    override fun getPreferredFocusedComponent(): JComponent = query

    override fun createCenterPanel(): JComponent = panel {
        currentDependency?.let { dependency ->
            row("Declared version:") { label(dependency.version).comment("The selected release pins this dependency to an exact version.") }
        }
        row("Package search:") {
            cell(query).resizableColumn().align(AlignX.FILL)
            cell(search)
        }
        row("AWT version:") {
            cell(awtVersion).comment("Clear to show releases for all AWT versions.")
        }
        row { scrollCell(table).align(Align.FILL) }.resizableRow()
        row {
            cell(back)
            cell(status).resizableColumn().align(AlignX.FILL)
            cell(previousPage)
            cell(nextPage)
        }
    }

    override fun doOKAction() {
        val selectedStorefront = storefront
        if (selectedStorefront == null) {
            val selected = packages?.items?.getOrNull(table.selectedRow) ?: return
            val page = request { client.versions(selected.id, activeVersion, 1, it) } ?: return
            showReleases(selected, page)
            return
        }
        val selected = releases?.items?.getOrNull(table.selectedRow) ?: return
        try {
            val result = selected.toDependency()
            require(result.name !in unavailableNames) { "A dependency named ${result.name} is already listed or is the package being created." }
            require(currentDependency == null || result.name == currentDependency.name) {
                "Select a release for ${currentDependency?.name}."
            }
            require(result != currentDependency) { "This release already matches the manifest." }
            dependency = result
            super.doOKAction()
        } catch (e: IllegalArgumentException) {
            setErrorText(e.message)
        }
    }

    private fun searchPackages() {
        val searchTerm = query.text.trim()
        val filter = awtVersion.text.trim()
        val page = request { client.search(searchTerm, filter, 1, it) } ?: return
        activeQuery = searchTerm
        activeVersion = filter
        packages = page
        showPackages()
    }

    private fun changePage(offset: Int) {
        val selected = storefront
        if (selected == null) {
            val number = (packages?.number ?: return) + offset
            packages = request { client.search(activeQuery, activeVersion, number, it) } ?: return
            showPackages()
        } else {
            val number = (releases?.number ?: return) + offset
            val page = request { client.versions(selected.id, activeVersion, number, it) } ?: return
            showReleases(selected, page)
        }
    }

    private fun showPackages() {
        storefront = null
        releases = null
        table.emptyText.text = "No Marketplace packages found"
        val rows = packages?.items.orEmpty().map {
            arrayOf(it.name, it.stableVersion ?: "—", it.description.lineSequence().firstOrNull().orEmpty())
        }
        render(arrayOf("Package", "Latest stable release", "Description"), rows, packages,
            "Packages")
        table.columnModel.getColumn(2).preferredWidth = JBUI.scale(340)
    }

    private fun showReleases(selected: MarketplaceClient.Storefront, page: MarketplaceClient.Page<MarketplaceClient.Release>) {
        storefront = selected
        releases = if (currentDependency == null) page else page.copy(
            items = page.items.filter { it.name == currentDependency.name }
        )
        table.emptyText.text = if (activeVersion.isBlank()) "No matching releases" else "No matching releases for AWT $activeVersion"
        val choices = releases?.items.orEmpty()
        val showCompatibility = currentDependency != null && activeVersion.isBlank() && targetVersion != null
        val columns = arrayOf("Release", "Minimum AWT", "Maximum AWT")
        val rows = choices.map {
            val row = arrayOf(it.version, it.minimumAwtVersion ?: "—", it.maximumAwtVersion ?: "—")
            if (!showCompatibility) row else row + when (it.supportsAwtVersion(checkNotNull(targetVersion))) {
                true -> "Compatible"
                false -> "Incompatible"
                null -> "Unknown"
            }
        }
        val label = if (activeVersion.isBlank()) selected.name else "${selected.name} · Compatible with AWT $activeVersion"
        render(if (showCompatibility) columns + "AWT $targetVersion" else columns, rows, page, label)
        val available = choices.indices.filter { !matchesCurrent(choices[it]) }
        val compatible = if (showCompatibility) {
            available.filter { choices[it].supportsAwtVersion(checkNotNull(targetVersion)) == true }
        } else available
        val preferred = compatible.firstOrNull { choices[it].version == selected.stableVersion }
            ?: compatible.firstOrNull() ?: available.firstOrNull() ?: -1
        if (preferred >= 0) table.setRowSelectionInterval(preferred, preferred)
    }

    private fun render(columns: Array<String>, rows: List<Array<String>>, page: MarketplaceClient.Page<*>?, label: String) {
        setErrorText(null)
        tableModel.setDataVector(rows.toTypedArray(), columns)
        if (rows.isNotEmpty()) table.setRowSelectionInterval(0, 0)
        val choosingRelease = storefront != null
        back.isVisible = choosingRelease
        search.isEnabled = !choosingRelease
        query.isEnabled = !choosingRelease
        awtVersion.isEnabled = !choosingRelease
        previousPage.isEnabled = page != null && page.number > 1
        nextPage.isEnabled = page?.hasNext == true
        status.text = page?.let { "$label · Page ${it.number}" } ?: " "
        setOKButtonText(when {
            !choosingRelease -> "Choose Release"
            currentDependency != null -> "Update Dependency"
            else -> "Add Dependency"
        })
        updateSelection()
    }

    private fun updateSelection() {
        val selected = releases?.items?.getOrNull(table.selectedRow)
        setOKActionEnabled(table.selectedRow >= 0 && (selected == null || !matchesCurrent(selected)))
    }

    private fun matchesCurrent(release: MarketplaceClient.Release): Boolean =
        currentDependency != null && release.version == currentDependency.version &&
            release.download.toString() == currentDependency.url

    private fun <T> request(load: (() -> Unit) -> T): T? {
        setErrorText(null)
        return try {
            ProgressManager.getInstance().run(object : Task.WithResult<T, Exception>(project, table, "Loading AWT Marketplace", true) {
                override fun compute(indicator: ProgressIndicator): T = load { indicator.checkCanceled() }
            })
        } catch (_: ProcessCanceledException) {
            null
        } catch (e: Exception) {
            setErrorText(e.message ?: "Could not load the AWT Marketplace.")
            null
        }
    }
}

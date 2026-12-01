package com.awt.helper

import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextBrowseFolderListener
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import javax.swing.DefaultComboBoxModel
import javax.swing.JComponent
import javax.swing.JTextField
import javax.swing.table.DefaultTableModel

class ManifestForm(private val project: Project? = null) {
    private val fields = linkedMapOf<String, JTextField>()
    private val minimumVersion = ComboBox<String>().apply { isEditable = true }
    private val maximumVersion = ComboBox(arrayOf("")).apply {
        isEditable = true
        renderer = SimpleListCellRenderer.create("") { it.ifEmpty { "No maximum" } }
    }
    val icon = imageField("Choose package icon")
    val preview = imageField("Choose package preview")
    private var committingDependencyEdit = false
    val type = ComboBox(arrayOf("0 — System", "1 — Plugin", "2 — Theme"))
    val system = JBCheckBox("System package")
    val tableModel = DefaultTableModel(arrayOf("Name", "Version constraint", "URL (direct download)"), 0)
    val table = JBTable(tableModel).apply {
        toolTipText = "Dependency URLs must be direct HTTP or HTTPS download links to ZIP packages."
        preferredScrollableViewportSize = JBUI.size(460, 100)
    }
    val panel: JComponent = JBScrollPane(panel {
        manifestFields()
        row("Type:") { cell(type) }
        row("System:") { cell(system) }
        group("Dependencies") {
            row {
                scrollCell(table).align(AlignX.FILL)
            }.rowComment("Find a package in the AWT Marketplace or enter its details manually. " +
                "Use a direct ZIP link, or leave the URL empty to declare a dependency without downloading it.")
            row {
                button("Find Dependency") { findDependency() }
                button("Add") { tableModel.addRow(arrayOf("", "*", "")) }
                    .applyToComponent { toolTipText = "Add a dependency manually" }
                button("Remove") {
                    if (table.selectedRow >= 0) tableModel.removeRow(table.selectedRow)
                }
            }
        }
    })

    init {
        loadTemplate()
    }

    internal fun setFrameworkVersions(releaseTags: List<String>) {
        val versions = releaseTags.map { if (it.startsWith("v", ignoreCase = true)) it.drop(1) else it }
            .filter(Manifest.VERSION::matches).distinct()
        minimumVersion.replaceVersionChoices(versions)
        maximumVersion.replaceVersionChoices(listOf("") + versions)
    }

    private fun ComboBox<String>.replaceVersionChoices(versions: List<String>) {
        val current = editor.item
        model = DefaultComboBoxModel(versions.toTypedArray()).apply { selectedItem = current }
    }

    fun load(manifest: Manifest) {
        val obj = json.toJsonTree(manifest).asJsonObject
        fields.forEach { (key, field) ->
            val value = obj[key]
            field.text = if (value.isJsonNull) "" else value.asString
        }
        type.selectedIndex = manifest.type
        system.isSelected = manifest.system_package == 1
        tableModel.rowCount = 0
        manifest.dependencies.forEach { dependency ->
            tableModel.addRow(arrayOf(dependency.name, dependency.version, dependency.url))
        }
    }

    fun read(): Manifest {
        commitDependencyEdit()

        val obj = JsonObject()
        fields.forEach { (key, field) ->
            val value = if (field.text.isBlank() && key !in REQUIRED_FIELDS) {
                JsonNull.INSTANCE
            } else {
                JsonPrimitive(field.text.trim())
            }
            obj.add(key, value)
        }
        obj.addProperty("type", type.selectedIndex)
        obj.addProperty("system_package", if (system.isSelected) 1 else 0)
        obj.add("dependencies", json.toJsonTree(readDependencies()))
        return selectedImages().applyTo(Manifest.read(json.toJson(obj))).also { manifest ->
            manifest.dependencies.forEach(DependencyLibraries::validateDownload)
        }
    }

    fun selectedImages() = PackageImages(
        icon = PackageImages.localFile(icon.text),
        preview = PackageImages.localFile(preview.text)
    )

    private fun imageField(title: String) = TextFieldWithBrowseButton().apply {
        val descriptor = FileChooserDescriptor(true, false, false, false, false, false)
            .withTitle(title)
            .withFileFilter { it.extension?.lowercase() in PackageImages.EXTENSIONS }
        addBrowseFolderListener(TextBrowseFolderListener(descriptor, project))
        toolTipText = "Choose a local image to copy into the package, or enter a package-relative path."
    }

    private fun commitDependencyEdit() {
        if (!table.isEditing || committingDependencyEdit) return

        // Swing notifies model listeners before it clears the active cell editor.
        // A validation listener may call read() again during that notification.
        committingDependencyEdit = true
        try {
            table.cellEditor.stopCellEditing()
        } finally {
            committingDependencyEdit = false
        }
    }

    fun listen(callback: () -> Unit) {
        fields.values.forEach { it.onTextChanged(callback) }
        type.addActionListener { callback() }
        system.addActionListener { callback() }
        tableModel.addTableModelListener { callback() }
    }

    private fun Panel.manifestFields() {
        FIELD_NAMES.forEach { key ->
            val component = when (key) {
                "minimum_awt_version" -> minimumVersion
                "maximum_awt_version" -> maximumVersion
                "icon" -> icon
                "preview_image" -> preview
                else -> JBTextField().apply { toolTipText = fieldTooltip(key) }
            }
            val field = when (component) {
                is ComboBox<*> -> component.editor.editorComponent as JTextField
                is TextFieldWithBrowseButton -> component.textField
                else -> component as JTextField
            }
            fields[key] = field
            val label = when (key) {
                "minimum_awt_version" -> "Minimum AWT version"
                "maximum_awt_version" -> "Maximum AWT version"
                else -> key.replace('_', ' ').replaceFirstChar { it.uppercase() }
            }
            row("$label:") {
                val input = cell(component).align(AlignX.FILL)
                when (key) {
                    "minimum_awt_version" -> input.comment("Select a published release or enter a custom version.")
                    "maximum_awt_version" -> input.comment("Select a release, enter a custom version, or leave blank for no maximum.")
                    "preview_image" -> input.comment("Local images are copied into data/icon/ and data/preview/ inside your package.")
                }
            }
        }
    }

    private fun fieldTooltip(key: String): String = when {
        key.endsWith("version") -> "AWT version: 1, 1.0, 1.0.0, optionally -prerelease"
        key == "name" -> "PHP identifier and folder name; letters, digits and underscores"
        else -> "Optional: empty values are saved as null"
    }

    private fun findDependency() {
        commitDependencyEdit()
        val minimum = fields.getValue("minimum_awt_version").text.trim()
        val filter = minimum.takeIf(MarketplaceClient::supportsFilter).orEmpty()
        val names = readDependencies().map { it.name }.toSet() + fields.getValue("name").text.trim()
        val dependency = MarketplacePicker(project, table, filter, names).choose() ?: return
        tableModel.addRow(arrayOf(dependency.name, dependency.version, dependency.url))
        table.setRowSelectionInterval(tableModel.rowCount - 1, tableModel.rowCount - 1)
    }

    private fun readDependencies(): List<Dependency> = (0 until tableModel.rowCount).map { row ->
        Dependency(
            name = dependencyValue(row, 0, ""),
            version = dependencyValue(row, 1, "*"),
            url = dependencyValue(row, 2, "")
        )
    }

    private fun dependencyValue(row: Int, column: Int, default: String): String =
        (tableModel.getValueAt(row, column) ?: default).toString()

    private fun loadTemplate() {
        val template = requireNotNull(javaClass.getResourceAsStream("/awt/template-manifest.json"))
            .bufferedReader().use { it.readText() }
        val manifest = Manifest.read(template)
        load(manifest)
        setFrameworkVersions(listOf(manifest.minimum_awt_version))
    }

    private companion object {
        val REQUIRED_FIELDS = setOf("name", "version", "minimum_awt_version")
        val FIELD_NAMES = listOf(
            "name", "version", "minimum_awt_version", "maximum_awt_version", "author",
            "description", "icon", "preview_image", "license", "license_url"
        )
    }
}

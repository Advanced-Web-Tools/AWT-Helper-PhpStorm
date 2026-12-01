package com.awt.helper

import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.TextBrowseFolderListener
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.DocumentAdapter
import javax.swing.event.DocumentEvent
import javax.swing.text.JTextComponent

fun browseField(directory: Boolean, title: String, project: Project? = null) =
    TextFieldWithBrowseButton().apply {
        val descriptor = FileChooserDescriptor(!directory, directory, false, false, false, false)
            .withTitle(title)
        addBrowseFolderListener(TextBrowseFolderListener(descriptor, project))
    }

internal fun JTextComponent.onTextChanged(callback: () -> Unit) {
    document.addDocumentListener(object : DocumentAdapter() {
        override fun textChanged(e: DocumentEvent) = callback()
    })
}

package com.awt.helper

import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel

class InstallationForm {
    private val website = JBTextField("My Website")
    private val hostPath = JBTextField("/")

    val panel = panel {
        row("Database:") {
            label("SQLite").comment("AWT creates awt_db.sqlite in the framework directory.")
        }
        row("Website name:") { cell(website).align(AlignX.FILL) }
        row("Website URL path:") { cell(hostPath).align(AlignX.FILL) }
    }

    fun listen(callback: () -> Unit) {
        website.onTextChanged(callback)
        hostPath.onTextChanged(callback)
    }

    fun read(): InstallationInput =
        InstallationInput(website.text.trim(), hostPath.text.trim().ifBlank { "/" }).also { it.validate() }
}

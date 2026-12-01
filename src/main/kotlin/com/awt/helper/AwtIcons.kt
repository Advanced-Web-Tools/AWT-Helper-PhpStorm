package com.awt.helper

import com.intellij.openapi.util.IconLoader
import com.intellij.util.IconUtil

object AwtIcons {
    private val brandIcon = IconLoader.getIcon("/icons/awt-brand-icon.png", AwtIcons::class.java)

    @JvmField val project = IconUtil.scale(brandIcon, null, 16f / 512)
}

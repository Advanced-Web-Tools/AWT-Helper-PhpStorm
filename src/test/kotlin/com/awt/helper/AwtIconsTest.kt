package com.awt.helper

import com.intellij.openapi.util.IconLoader
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.awt.image.BufferedImage
import javax.swing.Icon

class AwtIconsTest : BasePlatformTestCase() {
    fun testBrandIconRendersForProjectTypeAndRunConfigurations() {
        IconLoader.activate()
        val projectTypeIcon = AwtProjectGenerator().logo
        assertSame(projectTypeIcon, AwtBuildType().icon)
        assertSame(projectTypeIcon, AwtServerType().icon)
        assertEquals(16, projectTypeIcon.iconWidth)
        assertEquals(16, projectTypeIcon.iconHeight)
        val image = paint(projectTypeIcon)
        assertEquals(0xff3b1825.toInt(), image.getRGB(1, 1))
        assertEquals(0xfff2769e.toInt(), image.getRGB(6, 5))
    }

    fun testPluginLogoRenders() {
        IconLoader.activate()
        val icon = IconLoader.getIcon("/META-INF/pluginIcon.svg", AwtIcons::class.java)
        assertEquals(40, icon.iconWidth)
        val image = paint(icon)
        assertEquals(0xff3b1825.toInt(), image.getRGB(5, 5))
        assertEquals(0xfff2769e.toInt(), image.getRGB(15, 14))
    }

    private fun paint(icon: Icon): BufferedImage {
        val image = BufferedImage(icon.iconWidth, icon.iconHeight, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
            icon.paintIcon(null, graphics, 0, 0)
        } finally {
            graphics.dispose()
        }
        return image
    }
}

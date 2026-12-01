package com.awt.helper

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class PackageMaintenanceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun validationReportsIndependentProblemsAndUsesTheConfiguredFrameworkVersion() {
        val root = temporary.newFolder().toPath()
        val pkg = Files.createDirectory(root.resolve("Blog"))
        val framework = root.resolve("framework")
        for (file in listOf("awt", "public/index.php", "bootstrap/boot.php",
            "awt_src/classes/package/manifest/reader/ManifestReader.php", "awt_data/config/awt_config.php")) {
            val path = framework.resolve(file)
            Files.createDirectories(path.parent)
            Files.writeString(path, "<?php const AWT_VERSION = '27.2.0';")
        }
        Files.writeString(pkg.resolve("manifest.json"), json.toJson(Manifest(
            name = "Blog", minimum_awt_version = "27.0.0", maximum_awt_version = "27.1.0",
            icon = "data/missing.png", preview_image = "previews/cover.png"
        )))
        val previews = Files.createDirectories(pkg.resolve("data/previews"))
        Files.writeString(previews.resolve("cover.png"), "image")
        val config = HelperConfig(packageName = "Blog", mode = FrameworkMode.REFERENCE,
            frameworkPath = framework.toString(), frameworkVersion = "27.0.0")
        val findings = validatePackage(root, config) { Php.InterpreterInfo(80400, emptySet(), false) }
        assertTrue(findings.any { it.file == pkg.resolve("main.php") })
        assertTrue(findings.any { it.field == "icon" })
        assertFalse(findings.any { it.field == "preview_image" })
        assertTrue(findings.any { it.field == "maximum_awt_version" && "27.2.0" in it.message })
        assertTrue(findings.any { it.settings && "zip" in it.message && !it.warning })
        assertTrue(findings.any { it.settings && "curl" in it.message && it.warning })
        assertTrue(compareAwtVersions("27.2.0-rc2", "27.2.0-rc10") < 0)
        assertTrue(compareAwtVersions("27.2.0-rc10", "27.2.0") < 0)
    }

    @Test fun dependencyUpdatePreservesOtherDependenciesAndCustomManifestFields() {
        val original = """
            {
              "name": "Blog",
              "version": "1.0",
              "minimum_awt_version": "27.0.0",
              "type": 1,
              "custom": {"enabled": true},
              "dependencies": [
                {"name": "Core", "version": ">=1.0", "url": "https://example.org/old.zip", "custom": "keep"},
                {"name": "Local"}
              ]
            }
        """.trimIndent()
        val release = Dependency("Core", "2.0", "https://example.org/new.zip")
        val updated = replaceDependency(original, release)
        assertEquals(listOf(release, Dependency("Local")), Manifest.read(updated).dependencies)
        val parsed = JsonParser.parseString(updated).asJsonObject
        assertTrue(parsed.getAsJsonObject("custom")["enabled"].asBoolean)
        assertEquals("keep", parsed.getAsJsonArray("dependencies")[0].asJsonObject["custom"].asString)
    }
}

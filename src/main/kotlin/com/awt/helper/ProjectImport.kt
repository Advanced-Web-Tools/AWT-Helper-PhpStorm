package com.awt.helper

import com.intellij.openapi.project.Project
import git4idea.commands.Git
import java.net.URI
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.attribute.BasicFileAttributes

sealed interface PackageSource {
    data class Template(val manifest: Manifest, val images: PackageImages) : PackageSource
    data class Local(val directory: Path) : PackageSource
    data class Repository(val url: String) : PackageSource
}

object ProjectImport {
    private val localState = setOf(".awt", ".idea")
    private val rootEntries = setOf(
        ".git", ".gitignore", ".gitmodules", ".gitattributes", ".github", ".gitlab", ".gitlab-ci.yml",
        "build", "build.sh", "build.bat", "releases"
    )
    private val sshRemote = Regex("""(?:[\w.-]+@)?(?:[\w.-]+|\[[\da-fA-F:]+]):[^:\s\\][^\s\\]*""")

    fun validateRemote(url: String): String {
        val uri = runCatching { URI(url) }.getOrNull()
        val valid = if (url.contains("://")) {
            uri != null && uri.scheme in setOf("https", "http", "ssh", "git") &&
                uri.host != null && !uri.path.isNullOrBlank() && uri.path != "/" &&
                uri.rawQuery == null && uri.rawFragment == null &&
                (uri.rawUserInfo == null || uri.scheme == "ssh" && !uri.userInfo.contains(':'))
        } else sshRemote.matches(url) && !url.startsWith("-")
        require(valid) { "Enter a Git clone URL without embedded credentials. Use HTTPS or SSH for private repositories." }
        return url
    }

    fun stage(source: PackageSource, project: Project, destination: Path, target: Path, check: () -> Unit) {
        when (source) {
            is PackageSource.Local -> {
                val original = source.directory.toRealPath()
                require(!target.toRealPath().startsWith(original) && !destination.parent.toRealPath().startsWith(original)) {
                    "Choose a project location outside the source directory."
                }
                Files.walkFileTree(original, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        check()
                        val relative = original.relativize(dir)
                        if (dir.parent == original && dir.fileName.toString() in localState) return FileVisitResult.SKIP_SUBTREE
                        Files.createDirectory(destination.resolve(relative))
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        check()
                        if (file.parent == original && file.fileName.toString() in localState + ".git") return FileVisitResult.CONTINUE
                        require(attrs.isRegularFile || attrs.isSymbolicLink) { "Unsupported project file: ${original.relativize(file)}." }
                        Files.copy(file, destination.resolve(original.relativize(file)), NOFOLLOW_LINKS, COPY_ATTRIBUTES)
                        return FileVisitResult.CONTINUE
                    }
                })
            }
            is PackageSource.Repository -> {
                val url = validateRemote(source.url)
                Git.getInstance().clone(project, destination.parent.toFile(), url, destination.fileName.toString()).throwOnError()
                check()
                localState.forEach { Archives.deleteTree(destination.resolve(it)) }
            }
            is PackageSource.Template -> error("Select a local directory or Git repository to import.")
        }
    }

    fun arrangePackage(root: Path, check: () -> Unit = {}): Manifest {
        fun isPackage(directory: Path) = Files.isRegularFile(directory.resolve("manifest.json"), NOFOLLOW_LINKS) &&
            Files.isRegularFile(directory.resolve("main.php"), NOFOLLOW_LINKS)

        val directory = if (isPackage(root)) root else {
            val packages = Files.list(root).use { paths ->
                paths.filter {
                    Files.isDirectory(it, NOFOLLOW_LINKS) && it.fileName.toString() !in localState + rootEntries && isPackage(it)
                }.toList()
            }
            require(packages.size == 1) { "Expected one AWT package containing manifest.json and main.php at the root or in a direct subdirectory." }
            packages.single()
        }
        check()
        val manifest = Manifest.read(Files.readString(directory.resolve("manifest.json")))
        val namedDirectory = root.resolve(manifest.name)
        if (directory == root) {
            val entries = Files.list(root).use { paths -> paths.filter { it.fileName.toString() !in rootEntries }.toList() }
            Files.createDirectory(namedDirectory)
            for (entry in entries) {
                check()
                Files.move(entry, namedDirectory.resolve(entry.fileName))
            }
        } else if (directory.fileName.toString() != manifest.name) {
            if (Files.isDirectory(namedDirectory, NOFOLLOW_LINKS) && Files.isSameFile(directory, namedDirectory)) {
                val intermediate = Files.createTempDirectory(root, ".awt-package-")
                Files.move(directory, intermediate.resolve(directory.fileName))
                Files.move(intermediate.resolve(directory.fileName), namedDirectory)
                Files.delete(intermediate)
            } else Files.move(directory, namedDirectory)
        }
        return manifest
    }
}

package com.awt.helper

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.AuthData
import com.sun.net.httpserver.HttpServer
import git4idea.remote.GitHttpAuthDataProvider
import org.junit.Assume.assumeTrue
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

class ProjectImportGitTest : BasePlatformTestCase() {
    fun testClonesAuthenticatedOrganizationRepositoryThroughPhpStorm() {
        assumeTrue("Git executable is required", runCatching {
            ProcessBuilder("git", "--version").start().waitFor(5, TimeUnit.SECONDS)
        }.getOrDefault(false))
        val fixture = Files.createTempDirectory("awt-git-import-")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            val source = Files.createDirectory(fixture.resolve("source"))
            git(source, "init", "-b", "main")
            Files.writeString(source.resolve("manifest.json"), json.toJson(Manifest(name = "Blog")))
            Files.writeString(source.resolve("main.php"), "<?php // from Git")
            git(source, "add", "manifest.json", "main.php")
            git(source, "-c", "user.name=Fixture", "-c", "user.email=fixture@example.com",
                "-c", "commit.gpgSign=false", "commit", "-m", "Add package")
            git(source, "update-server-info")

            val gitDirectory = source.resolve(".git")
            val prefix = "/organization/private.git/"
            val authorization = "Basic " + Base64.getEncoder().encodeToString("fixture:test-auth".toByteArray())
            server.createContext(prefix) { exchange ->
                exchange.use {
                    val path = gitDirectory.resolve(exchange.requestURI.path.removePrefix(prefix)).normalize()
                    when {
                        exchange.requestHeaders.getFirst("Authorization") != authorization -> {
                            exchange.responseHeaders.add("WWW-Authenticate", "Basic realm=\"AWT fixture\"")
                            exchange.sendResponseHeaders(401, -1)
                        }
                        path.startsWith(gitDirectory) && Files.isRegularFile(path) -> {
                            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
                            exchange.sendResponseHeaders(200, Files.size(path))
                            Files.copy(path, exchange.responseBody)
                        }
                        else -> exchange.sendResponseHeaders(404, -1)
                    }
                }
            }
            server.start()
            val url = "http://127.0.0.1:${server.address.port}${prefix.removeSuffix("/")}"
            val auth = object : GitHttpAuthDataProvider {
                override fun isSilent() = true
                override fun getAuthData(project: Project, url: String) = AuthData("fixture", "test-auth")
                override fun getAuthData(project: Project, url: String, login: String) = AuthData("fixture", "test-auth")
            }
            ExtensionTestUtil.maskExtensions(GitHttpAuthDataProvider.EP_NAME, listOf(auth), testRootDisposable)
            val stage = fixture.resolve("stage")
            val target = Files.createDirectory(fixture.resolve("target"))
            val cloned = ApplicationManager.getApplication().executeOnPooledThread(Callable {
                ProjectImport.stage(PackageSource.Repository(url), project, stage, target) {}
                ProjectImport.arrangePackage(stage)
            })

            assertEquals("Blog", PlatformTestUtil.waitForFuture(cloned, 30_000).name)
            assertEquals("<?php // from Git", Files.readString(stage.resolve("Blog/main.php")))
            assertEquals(url, git(stage, "remote", "get-url", "origin").trim())
        } finally {
            server.stop(0)
            Archives.deleteTree(fixture)
        }
    }

    private fun git(directory: Path, vararg arguments: String): String {
        val process = ProcessBuilder(listOf("git", "-c", "core.hooksPath=.git/no-hooks") + arguments)
            .directory(directory.toFile()).redirectErrorStream(true).start()
        try {
            assertTrue("Git fixture command timed out", process.waitFor(15, TimeUnit.SECONDS))
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(output, 0, process.exitValue())
            return output
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}

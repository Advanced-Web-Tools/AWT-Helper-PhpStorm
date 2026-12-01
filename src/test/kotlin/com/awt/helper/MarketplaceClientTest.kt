package com.awt.helper

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MarketplaceClientTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun searchesAndDownloadsTheSelectedReleaseThroughTheMarketplaceRedirect() {
        val base = "/api/v1/marketplace"
        val download = "$base/package/42/versions/91/download"
        withMarketplace { server, origin ->
            server.createContext("$base/package/search") { exchange ->
                val query = URLDecoder.decode(exchange.requestURI.rawQuery, Charsets.UTF_8)
                if (exchange.requestMethod != "GET" ||
                    query != "q=editör & tools&page=2&awt_current_version=27.2.0") {
                    exchange.respond(400, """{"message":"Unexpected search"}""")
                } else {
                    exchange.respond(200, """{"status":200,"message":"OK","data":{
                       "items":[{"id":42,"name":"Storefront Name","description":"An editor",
                        "latest_compatible_stable":null}],"page":2,"per_page":15,"total":32}}""")
                }
            }
            server.createContext("$base/package/42/versions") { exchange ->
                if (exchange.requestURI.rawQuery != "page=1&awt_current_version=27.2.0") {
                    exchange.respond(400, """{"message":"Expected compatibility filter"}""")
                } else {
                    exchange.respond(200, """{"status":200,"message":"OK","data":{"items":[{
                        "id":91,"package_id":42,"name":"Editor","version":"1.2.3-beta",
                        "minimum_awt_version":"27.2.0","maximum_awt_version":"",
                        "download_url":"$download"}],"page":1,"per_page":15,"total":1}}""")
                }
            }
            val file = "/storefront/42/packages/91/download/file"
            server.createContext(download) { exchange ->
                exchange.responseHeaders.add("Location", file)
                exchange.sendResponseHeaders(303, -1)
                exchange.close()
            }
            server.createContext(file) { exchange ->
                val zip = ByteArrayOutputStream().also { output ->
                    ZipOutputStream(output).use {
                        it.putNextEntry(ZipEntry("manifest.json"))
                        it.write("""{"name":"Editor"}""".toByteArray())
                    }
                }.toByteArray()
                exchange.sendResponseHeaders(200, zip.size.toLong())
                exchange.responseBody.use { it.write(zip) }
            }

            val marketplace = MarketplaceClient(origin)
            val found = marketplace.search("editör & tools", "27.2.0", 2)
            assertTrue(found.hasNext)
            val storefront = found.items.single()
            assertEquals(42L, storefront.id)
            assertNull(storefront.stableVersion)
            val versions = marketplace.versions(storefront.id, "27.2.0", 1)
            assertFalse(versions.hasNext)
            val release = versions.items.single()
            assertNull(release.maximumAwtVersion)
            assertEquals(true, release.supportsAwtVersion("27.2.0"))
            assertEquals(false, release.supportsAwtVersion("27.2.0-rc1"))
            val dependency = release.toDependency()
            assertEquals(Dependency("Editor", "1.2.3-beta", origin.resolve(download).toString()), dependency)
            assertEquals(42L, marketplace.storefrontFor(dependency)?.id)
            assertNull(marketplace.storefrontFor(dependency.copy(url = "https://other.example$download")))
            val root = temporary.newFolder().toPath()
            DependencyLibraries.download(root, listOf(dependency))
            assertTrue(Files.isRegularFile(root.resolve(".awt/dependencies/Editor/manifest.json")))
        }
    }

    @Test fun readsMarketplaceErrorsByHttpStatus() {
        withMarketplace { server, origin ->
            server.createContext("/api/v1/marketplace/package/search") {
                it.respond(400, """{"status":400,"message":"Invalid AWT version.","data":[]}""")
            }
            val failure = assertThrows(IllegalStateException::class.java) {
                MarketplaceClient(origin).search("editor", "", 1)
            }
            assertEquals("Marketplace request failed (HTTP 400). Invalid AWT version.", failure.message)
        }
    }

    private fun withMarketplace(test: (HttpServer, URI) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        try {
            test(server, URI("http://127.0.0.1:${server.address.port}"))
        } finally {
            server.stop(0)
        }
    }

    private fun HttpExchange.respond(status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}

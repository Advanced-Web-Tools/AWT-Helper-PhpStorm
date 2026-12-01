package com.awt.helper

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

internal class MarketplaceClient(private val origin: URI = URI("https://store.advancedwebtools.com")) {
    data class Page<T>(val items: List<T>, val number: Int, val perPage: Int, val total: Int) {
        val hasNext: Boolean get() = number.toLong() * perPage < total
    }

    data class Storefront(val id: Long, val name: String, val description: String, val stableVersion: String?)

    data class Release(
        val name: String,
        val version: String,
        val minimumAwtVersion: String?,
        val maximumAwtVersion: String?,
        val download: URI
    ) {
        fun supportsAwtVersion(target: String): Boolean? {
            val minimum = minimumAwtVersion?.takeIf(Manifest.VERSION::matches) ?: return null
            if (maximumAwtVersion != null && !Manifest.VERSION.matches(maximumAwtVersion)) return null
            return compareAwtVersions(target, minimum) >= 0 &&
                (maximumAwtVersion == null || compareAwtVersions(target, maximumAwtVersion) <= 0)
        }

        fun toDependency(): Dependency {
            require(Manifest.VERSION.matches(version)) { "This release version cannot be used in an AWT manifest." }
            return Dependency(name, version, download.toString()).also(DependencyLibraries::validateDownload)
        }
    }

    fun storefrontFor(dependency: Dependency): Storefront? {
        val download = runCatching { URI(dependency.url) }.getOrNull() ?: return null
        val path = download.path ?: return null
        val match = Regex("$BASE/package/([1-9][0-9]*)/versions/[1-9][0-9]*/download").matchEntire(path)
            ?: return null
        if (download != origin.resolve(path)) return null
        val id = match.groupValues[1].toLongOrNull() ?: return null
        return Storefront(id, dependency.name, "", null)
    }

    fun search(query: String, awtVersion: String, page: Int, check: () -> Unit = {}): Page<Storefront> {
        require(query.codePointCount(0, query.length) <= 200) { "Enter a search term of up to 200 characters." }
        return requestPage("/package/search", page, awtVersion, mapOf("q" to query), check) { item ->
            val stableKey = if (awtVersion.isBlank()) "latest_stable" else "latest_compatible_stable"
            Storefront(item["id"].asLong, item["name"].asString, item.stringOrNull("description").orEmpty(),
                item[stableKey]?.takeIf { it.isJsonObject }?.asJsonObject?.stringOrNull("version"))
        }
    }

    fun versions(storefront: Long, awtVersion: String, page: Int, check: () -> Unit = {}): Page<Release> {
        require(storefront > 0) { "Invalid Marketplace package ID." }
        return requestPage("/package/$storefront/versions", page, awtVersion, emptyMap(), check) { item ->
            val versionId = item["id"].asLong
            val path = "$BASE/package/$storefront/versions/$versionId/download"
            val download = origin.resolve(item["download_url"].asString)
            require(versionId > 0 && item["package_id"].asLong == storefront && download == origin.resolve(path)) {
                "Marketplace returned an invalid download link for this release."
            }
            Release(item["name"].asString, item["version"].asString, item.stringOrNull("minimum_awt_version"),
                item.stringOrNull("maximum_awt_version"), download)
        }
    }

    private fun <T> requestPage(
        path: String,
        page: Int,
        awtVersion: String,
        parameters: Map<String, String>,
        check: () -> Unit,
        parse: (JsonObject) -> T
    ): Page<T> {
        require(page > 0) { "Invalid Marketplace page." }
        require(awtVersion.isBlank() || supportsFilter(awtVersion)) {
            "Enter an AWT version such as 27.0.0, or clear the filter."
        }
        val query = (parameters + mapOf("page" to page.toString(), "awt_current_version" to awtVersion))
            .filterValues { it.isNotBlank() }
            .entries.joinToString("&") { (key, value) -> "$key=" + URLEncoder.encode(value, Charsets.UTF_8) }
        val data = get(origin.resolve("$BASE$path?$query"), check)
        return Page(data.getAsJsonArray("items").map { parse(it.asJsonObject) },
            data["page"].asInt, data["per_page"].asInt, data["total"].asInt)
    }

    private fun get(url: URI, check: () -> Unit): JsonObject {
        check()
        val connection = url.toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 10000
        connection.readTimeout = 10000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "AWT-Helper/1.0")
        try {
            val status = connection.responseCode
            check()
            if (status !in 200..299) {
                val detail = runCatching {
                    connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use {
                        JsonParser.parseReader(it).asJsonObject.stringOrNull("message")
                    }
                }.getOrNull()
                error(listOfNotNull("Marketplace request failed (HTTP $status).", detail).joinToString(" "))
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                JsonParser.parseReader(it).asJsonObject.getAsJsonObject("data")
            }.also { check() }
        } finally {
            connection.disconnect()
        }
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.takeIf { it.isNotBlank() }

    companion object {
        private const val BASE = "/api/v1/marketplace"
        private val AWT_VERSION = Regex("""\d+(?:\.\d+){0,2}""")
        fun supportsFilter(version: String): Boolean = version.length <= 32 && AWT_VERSION.matches(version)
    }
}

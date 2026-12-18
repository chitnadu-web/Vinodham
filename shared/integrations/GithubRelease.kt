package com.devxrohan.nuvora

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal data class ReleaseRepository(val owner: String, val name: String) {
    val api: HttpUrl get() = "https://api.github.com/".toHttpUrl().newBuilder()
        .addPathSegment("repos").addPathSegment(owner).addPathSegment(name)
        .addPathSegments("releases/latest").build()

    fun page(tag: String): HttpUrl = "https://github.com/".toHttpUrl().newBuilder()
        .addPathSegment(owner).addPathSegment(name).addPathSegments("releases/tag").addPathSegment(tag).build()
}

private val repositoryTag = Regex("""([A-Za-z0-9][A-Za-z0-9-]{0,38})/([A-Za-z0-9_.-]{1,100})""")
private val releaseTag = Regex("""[vV]?(\d{1,9})\.(\d{1,9})\.(\d{1,9})(?:-([0-9A-Za-z.-]{1,64}))?(?:\+[0-9A-Za-z.-]{1,64})?""")

internal fun releaseRepository(value: String): ReleaseRepository? {
    val match = repositoryTag.matchEntire(value.trim()) ?: return null
    val (owner, name) = match.destructured
    return if (name == "." || name == "..") null else ReleaseRepository(owner, name)
}

internal data class AppVersion(val major: Int, val minor: Int, val patch: Int, val prerelease: Boolean) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch, { !it.prerelease })
}

internal fun parseAppVersion(raw: String): AppVersion? {
    val values = releaseTag.matchEntire(raw.trim())?.groupValues ?: return null
    return AppVersion(values[1].toInt(), values[2].toInt(), values[3].toInt(), values[4].isNotBlank())
}

internal data class ReleaseApk(val name: String, val url: HttpUrl, val size: Long)

internal data class GithubRelease(
    val tag: String, val version: AppVersion, val notes: String, val page: HttpUrl, val apks: List<ReleaseApk>,
)

internal fun parseGithubRelease(json: JSONObject, repository: ReleaseRepository): GithubRelease? {
    if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
    val tag = json.optString("tag_name").trim()
    val version = parseAppVersion(tag)?.takeUnless(AppVersion::prerelease) ?: return null
    val notes = if (json.isNull("body")) "" else json.optString("body").take(32_000)
    val apks = repository.assets(json, tag).filter { it.name.endsWith(".apk", ignoreCase = true) }
        .map { ReleaseApk(it.name, it.url, it.size) }
    return GithubRelease(tag, version, notes, repository.page(tag), apks)
}

internal data class ReleaseAsset(val name: String, val url: HttpUrl, val size: Long, val sha256: String?)

internal fun ReleaseRepository.assets(json: JSONObject, tag: String): List<ReleaseAsset> {
    val assets = json.optJSONArray("assets") ?: return emptyList()
    return (0 until assets.length()).mapNotNull { index ->
        val asset = assets.optJSONObject(index) ?: return@mapNotNull null
        val name = asset.optString("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
        val url = asset.optString("browser_download_url").toHttpUrlOrNull() ?: return@mapNotNull null
        val path = url.pathSegments
        if (!url.isHttps || url.host != "github.com" || url.port != 443 ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || path.size != 6 ||
            !path[0].equals(owner, ignoreCase = true) ||
            !path[1].equals(this.name, ignoreCase = true) ||
            path.drop(2) != listOf("releases", "download", tag, name)) return@mapNotNull null
        val checksum = asset.optString("digest").removePrefix("sha256:")
            .takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) }?.lowercase()
        ReleaseAsset(name, url, asset.optLong("size").coerceAtLeast(0), checksum)
    }
}

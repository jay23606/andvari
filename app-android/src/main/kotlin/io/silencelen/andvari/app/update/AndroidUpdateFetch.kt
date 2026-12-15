package io.silencelen.andvari.app.update

import io.silencelen.andvari.core.client.UpdateChannelRules
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.util.concurrent.TimeUnit

/** Redirects followed at most (GitHub's latest-asset address redirects once, to the asset's storage). */
private const val MAX_REDIRECTS = 5

/**
 * The update check's own client, apart from the account's: it carries no session, no cookie and no header of the
 * account. It follows no redirect itself (each hop is checked here), does not retry a request on its own, and bounds
 * the connect at 4 s and every request at 8 s, as the desktop's check does.
 */
private val updateHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()
}

/** One file of the update list: [url] by a plain GET, read under [cap] bytes. */
internal fun fetchUpdateFile(url: String, cap: Int): UpdateAnswer = fetchUpdateFileWith(updateHttpClient, url, cap)

/**
 * GET [url] with [client], following redirects by hand so that each hop is checked: never the retired host
 * ([UpdateChannelRules.mayAsk]), never from https down to http, and never to another host or port than the request's
 * own (GitHub's asset hosts from github.com only: [UpdateChannelRules.mayRedirect]). A body over [cap], declared or
 * read, is refused without being buffered whole.
 */
internal fun fetchUpdateFileWith(client: OkHttpClient, url: String, cap: Int): UpdateAnswer {
    var uri = runCatching { URI(url) }.getOrNull() ?: return UpdateAnswer.Refused
    val start = uri
    repeat(MAX_REDIRECTS + 1) {
        if (!UpdateChannelRules.mayAsk(uri)) return UpdateAnswer.Refused
        val address = uri.toString().toHttpUrlOrNull() ?: return UpdateAnswer.Refused
        // A plain GET, the body asked as it lies, so the bytes verified are the bytes served.
        val request = Request.Builder().url(address).get().header("Accept-Encoding", "identity").build()
        val response = try {
            client.newCall(request).execute()
        } catch (_: Exception) {
            return UpdateAnswer.Failed
        }
        response.use { r ->
            val status = r.code
            if (status in 300..399) {
                val next = r.header("Location") ?: return UpdateAnswer.Missing
                val target = runCatching { uri.resolve(next) }.getOrNull() ?: return UpdateAnswer.Refused
                if (uri.scheme.equals("https", ignoreCase = true) && !target.scheme.equals("https", ignoreCase = true)) return UpdateAnswer.Refused
                if (!UpdateChannelRules.mayRedirect(start, target)) return UpdateAnswer.Refused
                uri = target
                return@use
            }
            if (status != 200) return UpdateAnswer.Missing
            val body = r.body ?: return UpdateAnswer.Failed
            if (body.contentLength() > cap) return UpdateAnswer.Refused
            val bytes = try {
                readBounded(body.byteStream(), cap)
            } catch (_: Exception) {
                return UpdateAnswer.Failed
            }
            return bytes?.let { UpdateAnswer.Body(it) } ?: UpdateAnswer.Refused
        }
    }
    return UpdateAnswer.Refused
}

/** At most [cap] bytes of [input]; null when it holds more, so an oversized body is never buffered whole. */
private fun readBounded(input: InputStream, cap: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > cap) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

package de.sparkarmy.service.notification

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.xml.parsers.DocumentBuilderFactory

/** Added: reads what YouTube and its hub send. Everything here comes from outside. */
object YouTubeFeed {

    data class Video(val id: String, val channelId: String, val channelName: String, val title: String, val published: Instant)

    private const val ATOM = "http://www.w3.org/2005/Atom"
    private const val YT = "http://www.youtube.com/xml/schemas/2015"
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

    /** Channel ids always look like this, on their own and in links. */
    private val CHANNEL_ID = Regex("(?<![A-Za-z0-9_-])UC[A-Za-z0-9_-]{22}(?![A-Za-z0-9_-])")

    fun findChannelId(input: String): String? = CHANNEL_ID.find(input)?.value

    /**
     * New and changed videos. Deleted ones have another element and are left out.
     * Throws an exception if [xml] is not valid.
     */
    fun parse(xml: ByteArray): List<Video> = entries(document(xml)).mapNotNull { entry ->
        Video(
            id = entry.text(YT, "videoId")?.takeIf { VIDEO_ID.matches(it) } ?: return@mapNotNull null,
            channelId = entry.text(YT, "channelId") ?: return@mapNotNull null,
            channelName = entry.text(ATOM, "name").orEmpty(),
            title = entry.text(ATOM, "title").orEmpty(),
            published = entry.text(ATOM, "published")?.let { OffsetDateTime.parse(it).toInstant() } ?: return@mapNotNull null
        )
    }

    /** Name of the channel a feed belongs to. */
    fun channelName(xml: ByteArray): String? = document(xml).text(ATOM, "name")

    private fun document(xml: ByteArray): Element {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        // Against files and addresses being read through entities.
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.isExpandEntityReferences = false
        val builder = factory.newDocumentBuilder()
        // Would print errors to the console.
        builder.setErrorHandler(null)
        return builder.parse(ByteArrayInputStream(xml)).documentElement
    }

    private fun entries(root: Element): List<Element> {
        val nodes = root.getElementsByTagNameNS(ATOM, "entry")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun Element.text(namespace: String, name: String): String? =
        getElementsByTagNameNS(namespace, name).item(0)?.textContent?.trim()?.ifEmpty { null }

    /** Checks the header `X-Hub-Signature`, e.g. `sha1=0a1b…`. */
    fun isSigned(body: ByteArray, header: String?, secret: String): Boolean {
        val parts = header?.split('=', limit = 2)?.takeIf { it.size == 2 } ?: return false
        val algorithm = when (parts[0].lowercase()) {
            "sha1" -> "HmacSHA1"
            "sha256" -> "HmacSHA256"
            else -> return false
        }
        val mac = Mac.getInstance(algorithm)
        mac.init(SecretKeySpec(secret.toByteArray(), algorithm))
        val expected = mac.doFinal(body).joinToString("") { "%02x".format(it) }
        // Takes the same time for every wrong signature.
        return MessageDigest.isEqual(expected.toByteArray(), parts[1].trim().lowercase().toByteArray())
    }
}

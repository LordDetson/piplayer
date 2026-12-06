package io.github.lorddetson.piplayer

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.w3c.dom.Element

class EntryPointsManifestTest {

    private val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml")).documentElement

    @Test
    fun `one MIME-only default audio share filter is advertised by MainActivity`() {
        val shares = filtersFor("android.intent.action.SEND")
        assertThat(shares).hasSize(1)
        val (activity, filter) = shares.single()
        assertThat(activity.android("name")).isEqualTo(".MainActivity")
        assertThat(filter.children("action").map { it.android("name") }).containsExactly("android.intent.action.SEND")
        assertThat(filter.children("category").map { it.android("name") }).containsExactly("android.intent.category.DEFAULT")
        val data = filter.children("data")
        assertThat(data.map { it.android("mimeType") }).containsExactlyInAnyOrder("audio/*", "application/ogg")
        assertThat(data).allMatch { it.attributes.length == 1 }
    }

    @Test
    fun `open-with stays limited to content audio and multiple shares are not advertised`() {
        assertThat(filtersFor("android.intent.action.SEND_MULTIPLE")).isEmpty()
        val views = filtersFor("android.intent.action.VIEW")
        assertThat(views).hasSize(1)
        val (activity, filter) = views.single()
        assertThat(activity.android("name")).isEqualTo(".MainActivity")
        assertThat(filter.children("category").map { it.android("name") }).containsExactly("android.intent.category.DEFAULT")
        assertThat(filter.children("data").map { it.android("scheme") to it.android("mimeType") })
            .containsExactlyInAnyOrder("content" to "audio/*", "content" to "application/ogg")
    }

    private fun filtersFor(action: String): List<Pair<Element, Element>> =
        manifest.children("application").single().let { it.children("activity") + it.children("activity-alias") }
            .flatMap { activity -> activity.children("intent-filter").map { activity to it } }
            .filter { (_, filter) -> filter.children("action").any { it.android("name") == action } }

    private fun Element.children(tag: String): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName == tag }

    private fun Element.android(name: String): String = getAttributeNS("http://schemas.android.com/apk/res/android", name)
}

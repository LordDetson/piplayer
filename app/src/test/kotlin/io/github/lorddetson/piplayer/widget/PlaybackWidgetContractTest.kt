package io.github.lorddetson.piplayer.widget

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.w3c.dom.Element

class PlaybackWidgetContractTest {
    @Test
    fun `one private app widget receives launcher updates through the framework`() {
        val manifest = read(File("src/main/AndroidManifest.xml"))
        val receiver = widgetReceiver(manifest)

        assertThat(receiver.android("exported")).isEqualTo("false")
        assertThat(receiver.elements("action").map { it.android("name") })
            .containsExactly("android.appwidget.action.APPWIDGET_UPDATE")
        assertThat(manifest.elements("service").filter { it.android("exported") == "true" }.map { it.android("name") })
            .containsExactly(".playback.PlaybackService")
    }

    @Test
    fun `the home screen widget resizes across both axes without periodic updates`() {
        val info = widgetInfo()

        assertThat(info.tagName).isEqualTo("appwidget-provider")
        assertThat(info.android("widgetCategory")).isEqualTo("home_screen")
        assertThat(info.android("resizeMode").split('|')).containsExactlyInAnyOrder("horizontal", "vertical")
        assertThat(info.android("minWidth")).isNotBlank()
        assertThat(info.android("minHeight")).isNotBlank()
        assertThat(info.android("updatePeriodMillis")).isEqualTo("0")
    }

    @Test
    fun `the initial remote views expose the artwork metadata and three transport controls`() {
        val layout = read(resource(widgetInfo().android("initialLayout"), "layout"))
        val elementsById = layout.elements("*").associateBy { it.android("id") }

        assertThat(elementsById["@+id/widget_artwork"]?.tagName).isEqualTo("ImageView")
        for (id in listOf("widget_title", "widget_artist")) {
            assertThat(elementsById["@+id/$id"]?.tagName).describedAs(id).isEqualTo("TextView")
        }
        for (id in listOf("widget_previous", "widget_play_pause", "widget_next")) {
            val control = elementsById["@+id/$id"]
            assertThat(control?.tagName).describedAs(id).isEqualTo("ImageButton")
            assertThat(control?.android("contentDescription")).describedAs(id).isNotBlank()
        }
    }

    private fun widgetInfo(): Element {
        val receiver = widgetReceiver(read(File("src/main/AndroidManifest.xml")))
        val metadata = receiver.elements("meta-data").single { it.android("name") == "android.appwidget.provider" }
        return read(resource(metadata.android("resource"), "xml"))
    }

    private fun widgetReceiver(manifest: Element): Element {
        val receivers = manifest.elements("receiver").filter { receiver ->
            receiver.elements("meta-data").any { it.android("name") == "android.appwidget.provider" }
        }
        assertThat(receivers).describedAs("manifest receivers with app-widget provider metadata").hasSize(1)
        return receivers.single()
    }

    private fun resource(reference: String, kind: String): File {
        assertThat(reference).startsWith("@$kind/")
        return File("src/main/res/$kind/${reference.substringAfter('/')}.xml")
    }

    private fun read(file: File): Element =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(file).documentElement

    private fun Element.android(name: String): String = getAttributeNS("http://schemas.android.com/apk/res/android", name)

    private fun Element.elements(tag: String): List<Element> =
        getElementsByTagName(tag).let { nodes -> List(nodes.length) { nodes.item(it) as Element } }
}

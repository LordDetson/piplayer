package io.github.lorddetson.piplayer.playback

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.xmlpull.v1.XmlPullParser

/** Android Auto reads the media app descriptor from the installed phone app. */
@RunWith(AndroidJUnit4::class)
class AndroidAutoManifestTest {

    @Test
    fun thePhoneAppDeclaresAndroidAutoMediaSupport() {
        val context = TestFiles.targetContext
        @Suppress("DEPRECATION") // This overload is available on API 30.
        val app = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        val descriptor = app.metaData?.getInt("com.google.android.gms.car.application") ?: 0
        assertThat(descriptor).describedAs("Android Auto descriptor resource ID in application metadata").isNotZero()

        context.resources.getXml(descriptor).use { xml ->
            val elements = buildList {
                while (xml.next() != XmlPullParser.END_DOCUMENT) {
                    if (xml.eventType == XmlPullParser.START_TAG) {
                        add(Triple(xml.depth, xml.name, xml.getAttributeValue(null, "name")))
                    }
                }
            }
            assertThat(elements).containsExactly(Triple(1, "automotiveApp", null), Triple(2, "uses", "media"))
        }
    }
}

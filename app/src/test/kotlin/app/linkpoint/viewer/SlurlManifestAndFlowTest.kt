package app.linkpoint.viewer

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SlurlManifestAndFlowTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun manifestDeclaresDeepLinksForSecondLifeSlHopAndMaps() {
        val manifestFile = resolveAppFile("src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
        val activities = doc.getElementsByTagName("activity")
        var foundMainActivity = false
        val customSchemes = mutableSetOf<String>()
        val webHosts = mutableSetOf<String>()
        val webPathPrefixes = mutableSetOf<String>()

        for (i in 0 until activities.length) {
            val activity = activities.item(i)
            val nameAttr = activity.attributes?.getNamedItem("android:name")?.nodeValue
            if (nameAttr == ".MainActivity") {
                foundMainActivity = true
                val launchMode = activity.attributes?.getNamedItem("android:launchMode")?.nodeValue
                assertTrue("MainActivity should use singleTask launchMode", launchMode == "singleTask")

                val children = activity.childNodes
                for (j in 0 until children.length) {
                    val filter = children.item(j)
                    if (filter.nodeName != "intent-filter") continue
                    var hasView = false
                    var hasDefault = false
                    var hasBrowsable = false
                    val filterSchemes = mutableSetOf<String>()
                    val filterHosts = mutableSetOf<String>()
                    val filterPaths = mutableSetOf<String>()

                    val filterChildren = filter.childNodes
                    for (k in 0 until filterChildren.length) {
                        val node = filterChildren.item(k)
                        val attrs = node.attributes ?: continue
                        when (node.nodeName) {
                            "action" -> if (attrs.getNamedItem("android:name")?.nodeValue == "android.intent.action.VIEW") {
                                hasView = true
                            }

                            "category" -> when (attrs.getNamedItem("android:name")?.nodeValue) {
                                "android.intent.category.DEFAULT" -> hasDefault = true
                                "android.intent.category.BROWSABLE" -> hasBrowsable = true
                            }

                            "data" -> {
                                attrs.getNamedItem("android:scheme")?.nodeValue?.let { filterSchemes += it }
                                attrs.getNamedItem("android:host")?.nodeValue?.let { filterHosts += it }
                                attrs.getNamedItem("android:pathPrefix")?.nodeValue?.let { filterPaths += it }
                            }
                        }
                    }

                    if (hasView && hasDefault && hasBrowsable) {
                        if (filterHosts.isEmpty()) {
                            customSchemes += filterSchemes
                        } else {
                            webHosts += filterHosts
                            webPathPrefixes += filterPaths
                        }
                    }
                }
            }
        }

        assertTrue("MainActivity must exist in AndroidManifest.xml", foundMainActivity)
        assertTrue("secondlife:// scheme must be registered", "secondlife" in customSchemes)
        assertTrue("sl:// scheme must be registered", "sl" in customSchemes)
        assertTrue("hop:// scheme must be registered", "hop" in customSchemes)
        assertTrue("maps.secondlife.com host must be registered", "maps.secondlife.com" in webHosts)
        assertTrue("/secondlife pathPrefix must be registered", "/secondlife" in webPathPrefixes)
    }

    @Test
    fun loginMapAndRootWireSlurlParsingAndConfirmation() {
        val mapScreen = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/MapScreen.kt").readText()
        assertTrue(mapScreen.contains("SlurlParser.parse(destination)"))
        // Coordinates now ride inside the parsed destination handed to the
        // shared teleport handler instead of being unpacked inline.
        assertTrue(mapScreen.contains("handleMapTeleportRequest("))
        assertTrue(mapScreen.contains("dest = dest,"))

        val loginScreen = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreen.kt").readText() +
            "\n" + resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/LoginScreenLogic.kt").readText()
        assertTrue(loginScreen.contains("Custom region or SLurl"))
        assertTrue(loginScreen.contains("login_custom_start_input"))
        assertTrue(loginScreen.contains("pendingLoginDestination"))

        val mainActivity = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/MainActivity.kt").readText()
        assertTrue(mainActivity.contains("Intent.ACTION_VIEW"))
        assertTrue(mainActivity.contains("handleExternalSlurl"))

        val root = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt").readText()
        assertTrue(root.contains("ExternalTeleportConfirmDialog"))
        assertTrue(root.contains("external_teleport_confirm"))
        assertTrue(root.contains("external_teleport_cancel"))
    }
}

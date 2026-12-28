package app.linkpoint.viewer.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class UiTextTest {

    private val baseContext: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun localizedContext(languageTag: String): Context {
        val config = Configuration(baseContext.resources.configuration)
        config.setLocale(Locale.forLanguageTag(languageTag))
        return baseContext.createConfigurationContext(config)
    }

    @Test
    fun dynamicStringResolvesVerbatim() {
        val text = UiText.DynamicString("Region Ahern (128, 128)")
        assertEquals("Region Ahern (128, 128)", text.asString(baseContext))
    }

    @Test
    fun stringResourceResolvesPlainAndFormattedArgs() {
        val plain = UiText.StringResource(R.string.world_build_studio_all_faces)
        assertEquals("All Faces", plain.asString(localizedContext("en")))

        val formatted = UiText.StringResource(R.string.world_build_studio_face_indexed, 3)
        assertEquals("Face F3", formatted.asString(localizedContext("en")))
    }

    @Test
    fun pluralResourceResolvesEnglishSingularAndPlural() {
        val en = localizedContext("en")
        assertEquals(
            "1 resident",
            UiText.PluralResource(R.plurals.world_map_resident_count, 1, 1).asString(en),
        )
        assertEquals(
            "0 residents",
            UiText.PluralResource(R.plurals.world_map_resident_count, 0, 0).asString(en),
        )
        assertEquals(
            "14 residents",
            UiText.PluralResource(R.plurals.world_map_resident_count, 14, 14).asString(en),
        )
    }

    @Test
    fun pluralResourceResolvesRussianOneFewAndManyForms() {
        val ru = localizedContext("ru")
        val one = UiText.PluralResource(R.plurals.world_map_resident_count, 1, 1).asString(ru)
        val few = UiText.PluralResource(R.plurals.world_map_resident_count, 2, 2).asString(ru)
        val many = UiText.PluralResource(R.plurals.world_map_resident_count, 5, 5).asString(ru)

        assertTrue("Expected count in Russian 'one' form: $one", "1" in one)
        assertTrue("Expected count in Russian 'few' form: $few", "2" in few)
        assertTrue("Expected count in Russian 'many' form: $many", "5" in many)
        // Russian distinguishes one (житель), few (жителя), and many (жителей)
        assertNotEquals(one.replace("1", "#"), few.replace("2", "#"))
        assertNotEquals(few.replace("2", "#"), many.replace("5", "#"))
    }

    @Test
    fun pluralResourceResolvesArabicPluralCategories() {
        val ar = localizedContext("ar")
        val zero = UiText.PluralResource(R.plurals.world_map_resident_count, 0, 0).asString(ar)
        val one = UiText.PluralResource(R.plurals.world_map_resident_count, 1, 1).asString(ar)
        val two = UiText.PluralResource(R.plurals.world_map_resident_count, 2, 2).asString(ar)
        val few = UiText.PluralResource(R.plurals.world_map_resident_count, 5, 5).asString(ar)
        val many = UiText.PluralResource(R.plurals.world_map_resident_count, 15, 15).asString(ar)

        assertTrue("Expected non-blank Arabic zero form", zero.isNotBlank())
        assertTrue("Expected non-blank Arabic one form", one.isNotBlank())
        assertTrue("Expected non-blank Arabic two form", two.isNotBlank())
        assertTrue("Expected non-blank Arabic few form", few.isNotBlank())
        assertTrue("Expected non-blank Arabic many form", many.isNotBlank())
        assertNotEquals(one, two)
        assertNotEquals(two, few)
    }

    @Test
    fun nestedUiTextArgumentsResolveRecursively() {
        val en = localizedContext("en")
        val innerAvatars = UiText.PluralResource(R.plurals.world_minimap_nearby_avatars, 3, 3)
        val innerFriends = UiText.PluralResource(R.plurals.world_minimap_friend_count, 1, 1)
        val outer = UiText.StringResource(
            R.string.world_minimap_cd_restricted_roles,
            "128m",
            innerAvatars,
            innerFriends,
        )
        assertEquals(
            "Mini-Map, zoom 128m, 3 nearby avatars, 1 friend",
            outer.asString(en),
        )
    }

    @Test
    fun equalityAndHashCodeCompareArgsByValue() {
        val a = UiText.StringResource(R.string.world_build_studio_face_indexed, 2)
        val b = UiText.StringResource(R.string.world_build_studio_face_indexed, 2)
        val c = UiText.StringResource(R.string.world_build_studio_face_indexed, 3)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)

        val p1 = UiText.PluralResource(R.plurals.world_map_resident_count, 2, 2)
        val p2 = UiText.PluralResource(R.plurals.world_map_resident_count, 2, 2)
        val p3 = UiText.PluralResource(R.plurals.world_map_resident_count, 3, 3)
        assertEquals(p1, p2)
        assertEquals(p1.hashCode(), p2.hashCode())
        assertNotEquals(p1, p3)
    }
}

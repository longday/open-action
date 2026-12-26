package io.longday.openaction.ui.main

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamProfilesTest {
    private val values = mutableMapOf<String, String>()
    private fun open(defaultName: String = "Default") = StreamProfiles(preferences(values), defaultName)

    @Test fun freshInstallHasNoDestination() {
        assertTrue(open().items.isEmpty())
        assertNull(open().selected)
    }

    @Test fun upgradeMovesCredentialsOnceAndKeepsVideoOptions() {
        values["rtmp_url"] = "rtmp://example.org/live/key"
        values["rtmp_ssid"] = " Studio | 1 "
        values["rtmp_psk"] = " secret,1 "
        values["rtmp_quality"] = "high"
        val migrated = open("Standard").selected!!
        assertFalse(values.containsKey("rtmp_url"))
        assertFalse(values.containsKey("rtmp_ssid"))
        assertFalse(values.containsKey("rtmp_psk"))
        assertEquals("high", values["rtmp_quality"])

        val reopened = open()
        val profile = reopened.items.single()
        assertEquals(migrated.id, profile.id)
        assertTrue(profile.ready)
        assertEquals(profile.id, reopened.selected?.id)
        assertEquals("Standard", profile.name)
        assertEquals("rtmp://example.org/live/key", profile.url)
        assertEquals(" Studio | 1 ", profile.ssid)
        assertEquals(" secret,1 ", profile.password)
        assertFalse(profile.toString().contains(profile.url))
        assertFalse(profile.toString().contains(profile.password))
    }

    @Test fun migratedUrlOverTheWireLimitRemainsEditableButCannotStart() {
        val atLimit = "rtmp://a/" + "x".repeat(217) + "я"
        values["rtmp_url"] = atLimit + "x"
        values["rtmp_ssid"] = "Studio"
        val store = open()
        val migrated = store.selected!!
        assertFalse(migrated.ready)
        assertEquals(atLimit + "x", migrated.url)
        store.save(migrated.id, migrated.name, atLimit, migrated.ssid, "")
        assertTrue(open().selected!!.ready)
    }

    @Test fun eachLegacyFieldAloneCreatesAnEditableSelection() {
        for (key in listOf("rtmp_url", "rtmp_ssid", "rtmp_psk")) {
            values.clear()
            values[key] = "legacy"
            val store = open()
            val profile = store.selected!!
            assertFalse(profile.ready)
            assertEquals(if (key == "rtmp_url") "legacy" else "", profile.url)
            assertEquals(if (key == "rtmp_ssid") "legacy" else "", profile.ssid)
            assertEquals(if (key == "rtmp_psk") "legacy" else "", profile.password)
            store.save(profile.id, "Fixed", "rtmp://example.org", "Public", "")
            assertEquals(profile.id, open().items.single().id)
            val fixed = open().selected!!
            assertTrue(fixed.ready)
            assertEquals("", fixed.password)
        }
    }

    @Test fun renamePreservesOrderAndDoesNotMutateAnEarlierSnapshot() {
        val store = open()
        store.save(null, "First", "rtmp://one", "Private", "secret")
        val first = store.selected!!
        store.save(null, "Second", "rtmp://two", "Public", "")
        val second = store.selected!!
        store.save(first.id, "  Renamed  ", "rtmp://three", " Network, | ", " password ")
        assertEquals("rtmp://one", first.url)
        assertEquals("secret", first.password)

        val reopened = open()
        assertEquals(listOf("Renamed", "Second"), reopened.items.map { it.name })
        assertEquals(first.id, reopened.selected?.id)
        assertEquals("rtmp://three", reopened.selected?.url)
        assertEquals(" Network, | ", reopened.selected?.ssid)
        assertEquals(" password ", reopened.selected?.password)
        reopened.select(second.id)
        val switched = open().selected!!
        assertEquals(second.id, switched.id)
        assertEquals("rtmp://two", switched.url)
        assertEquals("Public", switched.ssid)
        assertEquals("", switched.password)
    }

    @Test fun invalidEditsCannotReplaceProfilesOrChangeSelection() {
        val store = open()
        store.save(null, "Home", "rtmp://one", "Private", "secret")
        val first = store.selected!!
        store.save(null, "Office", "rtmp://two", "Public", "")
        val second = store.selected!!
        assertTrue(store.nameAvailable(" HOME ", first.id))
        assertFalse(store.nameAvailable(" HOME ", null))
        assertFalse(store.nameAvailable(" office ", first.id))
        fun reject(name: String = "New", url: String = "rtmp://new", ssid: String = "New") {
            assertThrows(IllegalArgumentException::class.java) { store.save(first.id, name, url, ssid, "") }
        }
        reject(name = " \t")
        reject(name = " office ")
        reject(url = " ")
        reject(ssid = "\t")
        val reopened = open()
        assertEquals(second.id, reopened.selected?.id)
        assertEquals("Home", reopened.items.first().name)
        assertEquals("rtmp://one", reopened.items.first().url)
        assertEquals("secret", reopened.items.first().password)
    }

    @Test fun deletingSelectionNeverFallsBackOrResurrectsDeletedCredentials() {
        values["rtmp_url"] = "rtmp://legacy"
        val store = open()
        val legacy = store.selected!!
        store.save(null, "Other", "rtmp://other", "Other", "private")
        val other = store.selected!!
        store.save(null, "Last", "rtmp://last", "Public", "")
        val last = store.selected!!
        store.delete(other.id)
        assertFalse(values.containsValue("private"))
        assertEquals(last.id, open().selected?.id)
        store.delete(last.id)
        assertNull(store.selected)
        val reopened = open()
        assertNull(reopened.selected)
        assertEquals(legacy.id, reopened.items.single().id)
        reopened.delete(legacy.id)
        assertFalse(values.containsValue("rtmp://legacy"))
        values["rtmp_url"] = "rtmp://old-binary"
        assertTrue(open().items.isEmpty())
        assertNull(open().selected)
    }

    // Exercise the Android preference boundary on the JVM, publishing writes only at apply().
    private fun preferences(data: MutableMap<String, String>): SharedPreferences = proxy { _, method, args ->
        when (method) {
            "contains" -> data.containsKey(args[0] as String)
            "getString" -> data[args[0] as String] ?: args[1]
            "edit" -> {
                val changes = mutableMapOf<String, String?>()
                proxy<SharedPreferences.Editor> { editor, operation, params ->
                    when (operation) {
                        "putString", "remove" -> {
                            changes[params[0] as String] = params.getOrNull(1) as String?
                            editor
                        }
                        "apply" -> changes.forEach { (key, value) ->
                            if (value == null) data.remove(key) else data[key] = value
                        }
                        else -> error(operation)
                    }
                }
            }
            else -> error(method)
        }
    }

    private inline fun <reified T> proxy(crossinline invoke: (Any, String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { self, method, args ->
            invoke(self, method.name, args.orEmpty())
        } as T
}

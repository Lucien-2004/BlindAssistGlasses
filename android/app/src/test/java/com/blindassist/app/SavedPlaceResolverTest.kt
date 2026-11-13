package com.blindassist.app

import com.blindassist.app.nav.LatLng
import com.blindassist.app.nav.Place
import com.blindassist.app.nav.SavedPlaceResolver
import com.blindassist.app.nav.SavedPlaceResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Against the response examples in BlindAssistDevice's saved-place navigation guide. */
class SavedPlaceResolverTest {

    @Test
    fun requestCarriesTheLanguage() {
        val zh = JSONObject(SavedPlaceResolver.requestJson(" 學校 "))
        assertEquals("學校", zh.getString("utterance"))
        assertEquals("zh-TW", zh.getString("language"))
        assertEquals("en-US", JSONObject(SavedPlaceResolver.requestJson("home")).getString("language"))
        assertEquals("zh-TW", JSONObject(SavedPlaceResolver.requestJson("台北101")).getString("language"))
    }

    @Test
    fun oneSavedPlace() {
        val r = SavedPlaceResolver.parse(
            """{"status":true,"matchType":"saved_place","confidence":1.0,"matchedText":"home",
               "destination":{"id":1,"name":"Home","address":"1 Home Road, Taipei","lat":25.033,"lng":121.5654}}"""
        )
        assertEquals(SavedPlaceResult.Match(Place("Home", "1 Home Road, Taipei", LatLng(25.033, 121.5654))), r)
    }

    @Test
    fun severalSavedPlaces() {
        val r = SavedPlaceResolver.parse(
            """{"status":true,"matchType":"ambiguous","query":"school","candidates":[
               {"id":2,"name":"School North","address":"North Campus","lat":25.01,"lng":121.51},
               {"id":3,"name":"School South","address":"South Campus","lat":25.02,"lng":121.52}]}"""
        ) as SavedPlaceResult.Ambiguous
        assertEquals(listOf("School North", "School South"), r.candidates.map { it.name })
        assertEquals(
            "找到2個常用地點：School North、School South。請說「帶我去」加上完整名稱",
            SavedPlaceResolver.ambiguousPrompt(r.candidates),
        )
    }

    @Test
    fun notASavedPlace() {
        assertEquals(
            SavedPlaceResult.NotFound("taipei 101"),
            SavedPlaceResolver.parse("""{"status":true,"matchType":"not_found","query":"taipei 101","destination":null}"""),
        )
        assertEquals(
            SavedPlaceResult.NotFound(null),
            SavedPlaceResolver.parse("""{"status":true,"matchType":"not_found","destination":null}"""),
        )
    }

    @Test
    fun unexpectedAnswersFallBackToGoogle() {
        assertNull(SavedPlaceResolver.parse("not json"))
        assertNull(SavedPlaceResolver.parse("""{"status":true,"matchType":"something_new"}"""))
        assertNull(SavedPlaceResolver.parse("""{"status":true,"matchType":"saved_place","destination":{"name":"x"}}"""))
        assertNull(SavedPlaceResolver.parse("""{"status":true,"matchType":"ambiguous","candidates":[]}"""))
    }

    @Test
    fun noServerMeansNoLookup() {
        assertNull(SavedPlaceResolver({ "" }).resolve("home"))
    }
}

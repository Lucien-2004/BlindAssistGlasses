package com.blindassist.app

import com.blindassist.app.speech.Command
import com.blindassist.app.speech.CommandParser
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandParserTest {
    @Test
    fun navigateWithPrefix() {
        assertEquals(Command.Navigate("全家便利商店", false), CommandParser.parse("帶我去全家便利商店"))
        assertEquals(Command.Navigate("台北車站", false), CommandParser.parse("請導航到台北車站。"))
        assertEquals(Command.Navigate("銘傳大學", false), CommandParser.parse("我想去 銘傳大學"))
    }

    @Test
    fun navigateNearest() {
        assertEquals(Command.Navigate("便利店", true), CommandParser.parse("去附近的便利店"))
        assertEquals(Command.Navigate("捷運站", true), CommandParser.parse("帶我去最近的捷運站"))
    }

    @Test
    fun bareGoOnlyAtStart() {
        // "到" inside a place name must not be treated as a navigation verb.
        assertEquals(Command.Unknown("今天天氣怎麼樣到底"), CommandParser.parse("今天天氣怎麼樣到底"))
    }

    @Test
    fun otherCommands() {
        assertEquals(Command.StopNavigation, CommandParser.parse("停止導航"))
        assertEquals(Command.DescribeScene, CommandParser.parse("前面有什麼"))
        assertEquals(Command.Repeat, CommandParser.parse("再說一次"))
        assertEquals(Command.Help, CommandParser.parse("這個怎麼用"))
    }

    @Test
    fun goHomeInChinese() {
        assertEquals(Command.Navigate("家", false), CommandParser.parse("回家"))
        assertEquals(Command.Navigate("家", false), CommandParser.parse("帶我回家"))
        assertEquals(Command.Navigate("家", false), CommandParser.parse("我想回家。"))
        assertEquals(Command.Navigate("學校", false), CommandParser.parse("回去學校"))
        assertEquals(Command.Navigate("家", false), CommandParser.parse("回到家"))
        // "回" alone is not a navigation verb.
        assertEquals(Command.Unknown("回答我"), CommandParser.parse("回答我"))
    }

    @Test
    fun savedPlaceNamesInLatinLettersKeepWorking() {
        // The zh-TW recogniser often returns English place names inside a Chinese sentence.
        assertEquals(Command.Navigate("home", false), CommandParser.parse("帶我去 home"))
    }

    @Test
    fun englishNavigation() {
        assertEquals(Command.Navigate("library", false), CommandParser.parse("Take me to the library"))
        assertEquals(Command.Navigate("Taipei Main Station", false), CommandParser.parse("navigate to Taipei Main Station."))
        assertEquals(Command.Navigate("school", false), CommandParser.parse("please go to school please"))
        assertEquals(Command.Navigate("pharmacy", true), CommandParser.parse("take me to the nearest pharmacy"))
        assertEquals(Command.Navigate("home", false), CommandParser.parse("Take me home"))
        assertEquals(Command.Navigate("home", false), CommandParser.parse("go home"))
    }

    @Test
    fun englishThatIsNotNavigation() {
        assertEquals(Command.Unknown("what is this"), CommandParser.parse("what is this"))
    }

    @Test
    fun bareAnswerToWhereToGoIsTheDestination() {
        org.junit.Assert.assertEquals("便利商店", com.blindassist.app.speech.CommandParser.bareDestination("在便利商店"))
        org.junit.Assert.assertEquals("便利商店", com.blindassist.app.speech.CommandParser.bareDestination("便利商店。"))
        org.junit.Assert.assertEquals("在", com.blindassist.app.speech.CommandParser.bareDestination("在"))
        org.junit.Assert.assertNull(com.blindassist.app.speech.CommandParser.bareDestination("  "))
        org.junit.Assert.assertNull(com.blindassist.app.speech.CommandParser.bareDestination("what is this"))
    }
}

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
}

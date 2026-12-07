package com.example.datapad.code

import com.example.datapad.files.Encoding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CodeTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** The coloured stretches as "KIND:text". */
    private fun colours(text: String, d: Dialect): List<String> {
        val s = Highlighter.scan(text, d)
        return (0 until s.count).map { "${s.token(it)}:${text.substring(s.start(it), s.end(it))}" }
    }

    @Test
    fun c64FindsWordsInsideRunTogetherText() {
        assertEquals(
            listOf("LINE:10", "KEYWORD:FOR", "NUMBER:1", "KEYWORD:TO", "NUMBER:10", "KEYWORD:?", "FUNCTION:CHR$", "NUMBER:65"),
            colours("10 FORI=1TO10:?CHR$(65)", Dialect.C64),
        )
        // The digits of a variable's name are not numbers.
        assertEquals(listOf("LINE:20", "NUMBER:5", "COMMENT:REM A1 \"X"), colours("20 A1=5:REM A1 \"X", Dialect.C64))
    }

    @Test
    fun msCommentsStringsAndNumbers() {
        assertEquals(
            listOf("KEYWORD:print", "STRING:\"REM '\"", "COMMENT:' tail"),
            colours("print \"REM '\" ' tail", Dialect.MS),
        )
        assertEquals(
            listOf("LINE:100", "NUMBER:&HFF", "KEYWORD:PRINT", "NUMBER:1.5E+3", "COMMENT:REM FOR"),
            colours("100 X = &HFF : PRINT#1.5E+3 : REM FOR", Dialect.MS),
        )
        // A name that only starts like a word is a name.
        assertEquals(emptyList<String>(), colours("FORMAT.X = TOTAL", Dialect.MS))
    }

    @Test
    fun turboBasicHasSubsMetastatementsAndLabels() {
        assertEquals(
            listOf("DIRECTIVE:\$INCLUDE", "STRING:\"A.INC\"", "KEYWORD:SUB", "LINE:again:", "KEYWORD:INCR"),
            colours("\$INCLUDE \"A.INC\"\nSUB Show\nagain:\n  INCR n", Dialect.TB),
        )
    }

    @Test
    fun spectrumWords() {
        assertEquals(
            listOf("LINE:10", "KEYWORD:BORDER", "NUMBER:1", "KEYWORD:GO", "KEYWORD:TO", "NUMBER:10"),
            colours("10 BORDER 1: GO TO 10", Dialect.ZX),
        )
    }

    @Test
    fun arduino() {
        assertEquals(
            listOf(
                "DIRECTIVE:#include", "STRING:<Servo.h>", "TYPE:void", "FUNCTION:setup",
                "COMMENT:/* a\nb */", "NUMBER:0x1F", "NUMBER:HIGH", "COMMENT:// end",
            ),
            colours("#include <Servo.h>\nvoid setup() { /* a\nb */ x = 0x1F + HIGH; } // end", Dialect.ARDUINO),
        )
    }

    @Test
    fun javaStringsWithEscapesAndAnnotations() {
        assertEquals(
            listOf("DIRECTIVE:@Override", "KEYWORD:public", "TYPE:String", "STRING:\"a\\\"//b\"", "STRING:'\\''"),
            colours("@Override public String s = \"a\\\"//b\" + '\\'';", Dialect.JAVA),
        )
    }

    @Test
    fun unfinishedTextDoesNotBreakAnyDialect() {
        for (d in Dialect.entries) {
            for (text in listOf("\"", "/*", "'", "#", "$", "&", "&H", "1E", ".", "@", "10", "REM", "?", "<", "\"\\")) {
                val s = Highlighter.scan(text, d)
                for (i in 0 until s.count) assertTrue("$d $text", s.end(i) <= text.length)
            }
        }
    }

    @Test
    fun guessesTheDialect() {
        assertEquals(Dialect.ARDUINO, Dialect.guess("blink.INO", ""))
        assertEquals(Dialect.JAVA, Dialect.guess("A.java", ""))
        assertEquals(Dialect.C64, Dialect.guess("a.bas", "10 POKE 53280,0"))
        assertEquals(Dialect.ZX, Dialect.guess("a.bas", "10 BORDER 0: PAPER 0"))
        assertEquals(Dialect.TB, Dialect.guess("a.bas", "SUB Hello\nEND SUB"))
        assertEquals(Dialect.MS, Dialect.guess("a.bas", "10 PRINT \"HI\""))
    }

    private fun apply(text: String, fix: Typing.Fix?) =
        if (fix == null) text else text.substring(0, fix.from) + fix.put + text.substring(fix.to)

    @Test
    fun enterNumbersAndIndents() {
        val basic = "10 PRINT\n"
        assertEquals("10 PRINT\n20 ", apply(basic, Typing.afterEnter(basic, 8, Dialect.MS)))
        // An empty numbered line ends the numbering.
        val empty = "10 PRINT\n20 \n"
        assertEquals("10 PRINT\n\n", apply(empty, Typing.afterEnter(empty, 12, Dialect.MS)))
        // In the middle of a program nothing is added.
        assertNull(Typing.afterEnter("10 A\n\n20 B", 4, Dialect.MS))
        assertNull(Typing.afterEnter("9999 A\n", 6, Dialect.ZX))
        val c = "  if (x) {\n"
        assertEquals("  if (x) {\n      ", apply(c, Typing.afterEnter(c, 10, Dialect.ARDUINO)))
        val brace = "    x;\n    }"
        assertEquals("    x;\n}", apply(brace, Typing.afterBrace(brace, 11, Dialect.JAVA)))
        assertNull(Typing.afterBrace("a = {}", 5, Dialect.JAVA))
    }

    @Test
    fun theWorkspaceComesBackAsItWasLeft() {
        val dir = folder.newFolder()
        val ws = Workspace()
        ws.add().apply {
            dialect = Dialect.TB
            name = "a.bas"
            path = "/x/a.bas"
            encoding = Encoding.CP866
            crlf = true
            base = "old"
            text = "new\nтекст"
            cursor = 3
        }
        ws.add().apply { dialect = Dialect.C64; name = "b.bas" }
        ws.add()
        ws.active = 1
        WorkspaceStore(dir).save(ws)

        val back = WorkspaceStore(dir).load()
        assertEquals(3, back.tabs.size)
        assertEquals(1, back.active)
        val a = back.tabs[0]
        assertEquals("new\nтекст", a.text)
        assertEquals("old", a.base)
        assertTrue(a.dirty)
        assertEquals(Encoding.CP866, a.encoding)
        assertEquals("/x/a.bas", a.path)
        assertFalse(back.tabs[1].dirty)
        assertNull(back.tabs[2].dialect)
        assertNull(back.tabs[2].path)
    }

    @Test
    fun closedTabsLeaveNoFilesAndAFrozenStoreWritesNothing() {
        val dir = folder.newFolder()
        val store = WorkspaceStore(dir)
        val ws = Workspace()
        val a = ws.add().apply { text = "secret" }
        store.save(ws)
        ws.close(a)
        store.save(ws)
        assertEquals(listOf("workspace.json"), dir.list()!!.toList())

        store.freeze()
        ws.add().text = "more"
        store.save(ws)
        assertEquals(listOf("workspace.json"), dir.list()!!.toList())
    }

    @Test
    fun newNamesDoNotRepeat() {
        val ws = Workspace()
        ws.add().name = ws.untitled(Dialect.MS)
        ws.add().name = ws.untitled(Dialect.C64)
        assertEquals(listOf("untitled1.bas", "untitled2.bas"), ws.tabs.map { it.name })
        assertEquals("untitled1.ino", ws.untitled(Dialect.ARDUINO))
    }
}

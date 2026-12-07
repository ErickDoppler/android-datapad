package com.example.datapad.runner

import com.example.datapad.code.Dialect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BasicTest {

    private fun run(source: String, d: Dialect = Dialect.MS, typed: String = "", rig: Rig = Rig(typed)): String {
        Basic(rig.env, d).run(source.trimIndent())
        return rig.screen()
    }

    private fun error(source: String, d: Dialect = Dialect.MS): String = try {
        Basic(Rig().env, d).run(source)
        "no error"
    } catch (e: RunError) {
        e.message!!
    }

    @Test fun numberedLinesLoopsAndGosub() {
        val out = run(
            """
            10 FOR I=1 TO 3
            20 GOSUB 100
            30 NEXT I
            40 PRINT "DONE": END
            100 PRINT I*10;
            110 RETURN
            """,
        )
        assertEquals(" 10  20  30 DONE", out)
    }

    @Test fun commodoreRunsItsWordsTogether() {
        val out = run(
            """
            10 FORI=1TO3:PRINTI;:NEXTI
            20 IFI>2THENPRINT"BIG":GOTO40
            30 PRINT"NO"
            40 A${'$'}="OK":PRINTA${'$'}
            """,
            Dialect.C64,
        )
        assertEquals(" 1  2  3 BIG\nOK", out)
    }

    @Test fun spectrum() {
        val out = run(
            """
            10 LET a${'$'}="HELLO WORLD"
            20 PRINT a${'$'}(1 TO 5);CHR${'$'} 33
            30 FOR n=5 TO 1: PRINT "NEVER": NEXT n
            40 DEF FN s(x)=x*x
            50 PRINT FN s(4): GO TO 70
            60 PRINT "SKIPPED"
            70 PRINT INT 2.7; " "; a${'$'}(7)
            """,
            Dialect.ZX,
        )
        assertEquals("HELLO!\n16\n2 W", out)
    }

    @Test fun structured() {
        val out = run(
            """
            DECLARE SUB Show (n)
            CONST Top = 4
            DIM total AS INTEGER
            i = 0
            DO WHILE i < Top
              i = i + 1
              IF i = 2 THEN
                PRINT "two";
              ELSEIF i = 3 THEN
                PRINT "three";
              ELSE
                SELECT CASE i
                  CASE 1: PRINT "one";
                  CASE IS > 3
                    PRINT "more";
                END SELECT
              END IF
            LOOP
            PRINT
            Show 3
            PRINT Fact(5); total
            k = 0
            WHILE k < 3: k = k + 1: WEND
            PRINT k
            END

            SUB Show (n)
              FOR j = 1 TO n: PRINT "*";: NEXT
              PRINT
            END SUB

            FUNCTION Fact (n)
              IF n <= 1 THEN Fact = 1 ELSE Fact = n * Fact(n - 1)
            END FUNCTION
            """,
            Dialect.TB,
        )
        assertEquals("onetwothreemore\n***\n 120  0\n 3", out)
    }

    @Test fun stringsDataAndInput() {
        val out = run(
            """
            INPUT "Name"; n${'$'}
            READ a, b${'$'}
            PRINT UCASE${'$'}(n${'$'}); " "; a + 1; b${'$'}; LEN(b${'$'})
            PRINT MID${'$'}("ABCDEF", 2, 3); INSTR("ABCABC", "CA")
            PRINT USING "##.## &"; 3.14159; "pi"
            DATA 41, "xy"
            """,
            typed = "bob\n",
        )
        assertEquals("Name? bob\nBOB  42 xy 2\nBCD 3\n 3.14 pi", out)
    }

    @Test fun filesLiveOnTheRamDrive() {
        val rig = Rig()
        val out = run(
            """
            OPEN "a.txt" FOR OUTPUT AS #1
            PRINT #1, "first"
            WRITE #1, "x,y", 5
            CLOSE #1
            OPEN "a.txt" FOR INPUT AS #1
            LINE INPUT #1, a${'$'}
            INPUT #1, b${'$'}, n
            PRINT a${'$'}; b${'$'}; n; EOF(1)
            CLOSE
            """,
            rig = rig,
        )
        assertEquals("firstx,y 5 -1", out)
        assertTrue(rig.drive.info("/@drive/A.TXT") != null)
    }

    @Test fun pokeReachesTheScreenAndPages() {
        val rig = Rig()
        run("POKE 0, &H1C : POKE 307200, 4 : PRINT PEEK(0); PEEK(307200)", rig = rig)
        assertTrue(rig.screen().contains("28  4"))
        run("CLS : LINE (10,10)-(20,20), 4, BF : CIRCLE (100,100), 10, 2 : PSET (5,5), 9", rig = rig)
        assertEquals(4, rig.machine.point(15, 15))
        assertEquals(2, rig.machine.point(110, 100))
        assertEquals(9, rig.machine.point(5, 5))
        run("DRAWPAGE 1 : PSET (1,1), 3 : SHOWPAGE 1 : PRINT PEEK(307200 + 641)", rig = rig)
        assertEquals(1, rig.machine.shown)
    }

    @Test fun messages() {
        val rig = Rig()
        rig.mail["area4/hello"] = ArrayDeque(listOf("Charge 18% "))
        val out = run(
            """
            N = GETAREAS("battery", A${'$'})
            PRINT N; A${'$'}(1); " "; GETVALUE${'$'}(A${'$'}(1), "level")
            OK = LISTENMESSAGE("area4", 1)
            C = STRTOINT(RECEIVEMESSAGE${'$'}("area4", "hello"))
            SENDMESSAGE "area4", "charge", C
            PRINT OK; C; STRTOFLOAT("-5.2 deg"); MYAREA${'$'}
            """,
            rig = rig,
        )
        assertEquals(" 2 area2 87\n-1  18 -5.2 area1", out)
        assertEquals(listOf("area4/charge=18"), rig.sent)
    }

    @Test fun errorsSayWhere() {
        assertEquals("DIVISION BY ZERO IN 20", error("10 A=0\n20 PRINT 1/A"))
        assertEquals("NO LINE 99 IN LINE 1", error("GOTO 99"))
        assertEquals("OUT OF MEMORY IN LINE 1", error("DIM A(5000000)"))
        assertTrue(error("10 SYS 64738", Dialect.C64).startsWith("NO MACHINE CODE"))
        assertTrue(error("FOR I = 1 TO 2 : PRINT \"x\" PRINT : NEXT").startsWith("SYNTAX ERROR"))
    }

    @Test fun stopEndsAnEndlessLoop() {
        val rig = Rig()
        val thread = Thread {
            try {
                Basic(rig.env, Dialect.MS).run("10 GOTO 10")
            } catch (_: Halt) {
            }
        }
        thread.start()
        Thread.sleep(50)
        rig.env.pause(true)
        Thread.sleep(50)
        rig.env.stop()
        thread.join(2000)
        assertTrue(!thread.isAlive)
    }
}

package com.example.datapad.runner

import com.example.datapad.code.Dialect
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the manuals in assets/runner/Docs promise, run. */
class ManualTest {

    private fun basic(source: String, d: Dialect = Dialect.MS, typed: String = ""): String {
        val rig = Rig(typed)
        return try {
            Basic(rig.env, d).run(source.trimIndent().replace('~', '$'))
            rig.screen()
        } catch (e: RunError) {
            "?" + e.message + "\n" + rig.screen()
        }
    }

    private fun c(source: String, d: Dialect, typed: String = ""): String {
        val rig = Rig(typed)
        return try {
            CLike(rig.env, d).run(source.trimIndent().replace('~', '$'))
            rig.screen()
        } catch (e: RunError) {
            "?" + e.message + "\n" + rig.screen()
        }
    }

    @Test fun values() {
        assertEquals(
            " 255  15  10  1000  3  1  8 -4",
            basic("PRINT &HFF; &O17; &B1010; 1E3; 7\\2; 7 MOD 2; 2^3; -2^2"),
        )
        assertEquals("-1  0  3 -4 -3", basic("PRINT 1=1; 1=2; CINT(2.6); INT(-3.5); FIX(-3.5)").trim())
    }

    @Test fun control() {
        val out = basic(
            """
            CONST WIDE = 640
            X = 0
            WHILE X < 3 : X = X + 1 : WEND
            DO WHILE X < 5 : X = X + 1 : LOOP
            DO : X = X + 1 : LOOP UNTIL X = 8
            SELECT CASE X
              CASE 1
                PRINT "A"
              CASE 4 TO 9
                PRINT "B";
              CASE ELSE
                PRINT "C"
            END SELECT
            ON 2 GOSUB first, second
            IF X > 0 THEN
              PRINT WIDE
            ELSEIF X = 0 THEN
              PRINT "Z"
            END IF
            END
            first: PRINT "1"; : RETURN
            second: PRINT "2"; : RETURN
            """,
        )
        assertEquals("B2 640", out)
    }

    @Test fun routinesAndData() {
        val out = basic(
            """
            DIM SHARED TOTAL
            SUB Add(N)
              TOTAL = TOTAL + N
              N = 0
            END SUB
            FUNCTION Fact(N)
              IF N < 2 THEN
                Fact = 1
              ELSE
                Fact = N * Fact(N - 1)
              END IF
            END FUNCTION
            DEF FNS(X) = X * X
            K = 5 : Add K : CALL Add(2)
            PRINT TOTAL; K; Fact(5); FNS(3)
            DATA 1, "four", FIVE
            READ A, B~, C~
            PRINT A; B~; C~
            RESTORE
            READ A : PRINT A
            """,
            Dialect.TB,
        )
        assertEquals(" 7  0  120  9\n 1 fourFIVE\n 1", out)
    }

    @Test fun strings() {
        val out = basic(
            """
            S~ = "Charge 18% "
            PRINT LEN(S~); LEFT~(S~, 2); RIGHT~("abc", 2); MID~(S~, 2, 3); S~(2 TO 4)
            PRINT INSTR(S~, "ge"); INSTR(3, "abab", "ab"); STRTOINT(S~); STRTOFLOAT("t=-2.5C")
            PRINT UCASE~("a"); LCASE~("B"); TRIM~("  x  "); STRING~(3, "-"); SPACE~(2); "|"; HEX~(255); BIN~(5); OCT~(8)
            PRINT USING "###.##"; 3.14159
            """,
        )
        assertEquals(" 11 Chbcharhar\n 5  3  18 -2.5\nAbx---  |FF10110\n  3.14", out)
    }

    @Test fun graphicsTimeSensorsAndFiles() {
        val out = basic(
            """
            LINE (0, 400)-(9, 409), 4, B
            LINE -(20, 420), 4
            LINE (30, 400)-STEP(5, 5), 5, BF
            CIRCLE (100, 400), 10, 6, , , .5
            CIRCLE (130, 400), 10, 6, , , , F
            PAINT (5, 405), 2, 4
            PSET STEP(1, 1), 3 : PRESET (1, 401)
            DRAWPAGE 1 : SHOWPAGE 1 : PCOPY 0, 1 : SCREEN 0, , 0, 0
            PALETTE 200, 255, 0, 0 : PALETTE
            POKE 921600, 77
            RANDOMIZE 5 : R = RND : R = RND(0)
            T = TIMER + TI : T~ = TIME~ + DATE~ + TI~
            H = SENSOR("heading") : IF TOUCH THEN X = TOUCHX + TOUCHY
            OPEN "notes.txt" FOR OUTPUT AS #1
            PRINT #1, "text" : WRITE #1, "A", 5 : CLOSE #1
            OPEN "notes.txt" FOR INPUT AS #1
            LINE INPUT #1, L~ : INPUT #1, A~, N : PRINT L~; A~; N; EOF(1); LOF(1) > 0 : CLOSE
            MKDIR "dir" : NAME "notes.txt" AS "b.txt" : PRINT EXISTS("b.txt") : KILL "b.txt"
            N = GETAREAS("battery", A~) : PRINT N; A~(1); " "; GETVALUE~(A~(1), "level"); MYAREA~
            SENDMESSAGE "area2", "note", "HI" : M~ = RECEIVEMESSAGE~("area2", "note")
            IF LISTENMESSAGE("area2", 0.05) THEN PRINT "X"
            PRINT PEEK(921600); POINT(5, 405); RGB(255, 255, 255) > 0; FRE(0) > 0
            """,
        )
        assertEquals("textA 5 -1 -1\n-1\n 2 area2 87area1\n 77  2 -1 -1", out)
    }

    @Test fun commodoreAndSpectrum() {
        assertEquals(
            "OK",
            basic(
                """
                10 PRINT CHR~(147)
                20 OPEN 1,8,2,"NAME,S,W":PRINT#1,"OK":CLOSE 1
                30 OPEN 1,8,2,"NAME,S,R":INPUT#1,A~:CLOSE 1:PRINT A~
                """,
                Dialect.C64,
            ).trim(),
        )
        assertEquals(
            "5101",
            basic(
                """
                10 DIM a~(10): LET a~(1)="x": PLOT INK 2;10,10: DRAW 5,5: CIRCLE 50,50,5
                20 PRINT (5 AND 1=1);(1 OR 0);NOT 1;INT (RND*1)+1
                """,
                Dialect.ZX,
            ).trim().take(4).let { it },
        )
    }

    @Test fun arduino() {
        val out = c(
            """
            #include <Arduino.h>
            #define N 3
            const int W = 640;
            enum Colour { A, B, C };
            struct P { int x; int y; };
            int grid[N][2];
            int twice(int v);
            int twice(int v) { return v * 2; }
            int twice(int a, int b) { return a + b; }
            void setup() {
              Serial.begin(9600);
              P p; p.x = 3;
              int list[] = {1, 2, 3};
              for (int v : list) print(v);
              println();
              println(String(3.14159, 3) + " " + 7 / 2 + " " + int(2.9) + " " + (int)2.9);
              Serial.println(255, HEX); Serial.println(1.5, 3); Serial.println(2.0);
              String s = "  ab "; s.trim(); s.toUpperCase(); println(s + s.length() + s[0]);
              println(twice(2) + twice(1, 2) + C + p.x + sizeof(list) / sizeof(list[0]));
              locate(10, 0);
              pset(1, 1, RED); line(0, 0, 5, 5, 1); rect(0, 0, 5, 5, 2); fillRect(9, 9, 2, 2, 3);
              circle(50, 50, 5, 4); fillCircle(50, 50, 3, 4); ellipse(9, 9, 3, 2, 1); fillEllipse(9, 9, 3, 2, 1);
              paint(2, 3, 1, 2);
              palette(200, 1, 2, 3); resetPalette(); drawPage(1); showPage(1); copyPage(0, 1); drawPage(0); showPage(0);
              poke(921600, 9); println(peek(921600) + point(600, 400) + rgb(0, 0, 0));
              randomSeed(1); int r = random(5) + random(2, 4);
              println(map(5, 0, 10, 0, 100) + constrain(9, 0, 3) + sq(3) + abs(-1) + max(1, 2) + min(1, 2));
              double m = sqrt(4) + pow(2, 3) + exp(0) + log(1) + log10(10) + atan2(1, 1) + radians(180) + degrees(PI) + TWO_PI + HALF_PI + floor(1.5) + ceil(1.5) + round(1.5);
              delay(1); delayMicroseconds(10); long t = millis() + micros();
              writeFile("a", "1"); appendFile("a", "2"); println(readFile("a") + fileExists("a")); mkdir("d"); println(listFiles().length > 0); deleteFile("a");
              String[] a = getareas("battery"); println(a.length + " " + getvalue(a[0], "level") + myarea());
              sendmessage("area2", "note", 42); String msg = receivemessage("area2", "note"); listenmessage("area2", 0.05);
              println(strtoint("Charge 18% ") + strtofloat("2.5"));
              pinMode(1, OUTPUT); digitalWrite(1, HIGH); analogWrite(1, 5); println(digitalRead(1) + analogRead(A0));
              float h = sensor("heading"); int k = key(); boolean td = touched(); int tx = touchX() + touchY();
              exit();
            }
            void loop() {}
            """,
            Dialect.ARDUINO,
        )
        assertEquals(listOf("123", "3.142 3 2 2", "FF", "1.500", "2.00", "AB2A", "15", "9", "66", "121", "1", "2 87area1", "20.50", "0"), printed(out))
    }

    @Test fun java() {
        val out = c(
            """
            import java.util.*;
            public class Main {
                static final int N = 2;
                public static void main(String[] args) {
                    int[] a = new int[3];
                    System.arraycopy(new int[]{1, 2, 3}, 0, a, 0, 3);
                    for (int v : a) System.out.print(v);
                    System.out.println();
                    try { throw new RuntimeException("bad"); } catch (Exception e) { System.out.println(e); } finally { System.out.println("f"); }
                    System.out.println(Math.max(1, 2) + Math.abs(-1) + (int) Math.hypot(3, 4) + (int) Math.toDegrees(Math.PI) + (int) Math.E);
                    double d = Math.random() + Math.toRadians(1) + Math.atan(1) + Math.pow(2, 2) + Math.sqrt(4) + Math.round(1.5) + Math.floor(1.5) + Math.ceil(1.5);
                    System.out.println(Integer.parseInt("5") + Long.parseLong("6") + (int) Double.parseDouble("7"));
                    System.out.println(Integer.toString(5) + Integer.toHexString(255) + String.valueOf(3) + (Integer.MAX_VALUE > 0));
                    System.out.println("" + Character.isDigit('1') + Character.isLetter('a') + Character.isUpperCase('a') + Character.toUpperCase('b') + Character.toLowerCase('C'));
                    StringBuilder b = new StringBuilder(); b.append("abc").insert(0, "x").deleteCharAt(0); b.setCharAt(0, 'z'); b.reverse(); b.setLength(2);
                    System.out.println(b.toString() + b.length() + b.charAt(0));
                    Random r = new Random(); r.setSeed(3); int q = r.nextInt() + r.nextInt(4); r.nextDouble(); r.nextBoolean();
                    String[] parts = "a,b".split(",");
                    System.out.println(parts.length + "ab".compareTo("ab") + " " + ("a" + "b" == "ab"));
                    long t = System.currentTimeMillis(); Thread.sleep(1);
                    Shape s = new Square(3);
                    System.out.println(s.area() + " " + (s instanceof Square));
                    println(getareas("battery").length);
                }
            }
            class Shape { int side; Shape(int s) { side = s; } int area() { return 0; } }
            class Square extends Shape { Square(int s) { super(s); } int area() { return side * side; } }
            """,
            Dialect.JAVA,
        )
        assertEquals(listOf("123", "bad", "f", "190", "18", "5ff3true", "truetruefalseBc", "cb2c", "2 true", "9 true", "2"), printed(out))
    }

    @Test fun midlet() {
        val out = c(
            """
            public class Game extends MIDlet {
                public void startApp() {
                    Board b = new Board();
                    Display.getDisplay(this).setCurrent(b);
                    b.repaint();
                    println(b.getWidth() + " " + b.getHeight() + " " + (b.getGameAction(50) == Canvas.UP));
                    notifyDestroyed();
                }
            }
            class Board extends Canvas {
                protected void paint(Graphics g) {
                    g.setColor(255, 0, 0); g.setColor(0x00FF00); g.setPaletteColor(3); g.setGrayScale(128);
                    g.drawLine(0, 300, 5, 305); g.drawRect(1, 300, 5, 5); g.fillRect(1, 300, 5, 5);
                    g.drawArc(100, 300, 20, 20, 0, 90); g.fillArc(100, 300, 20, 20, 0, 90);
                    g.fillTriangle(0, 400, 5, 400, 0, 405);
                    g.translate(1, 1);
                    g.drawString("x", 10, 440, Graphics.TOP | Graphics.LEFT); g.drawChar('y', 30, 440, Graphics.BOTTOM | Graphics.HCENTER);
                }
            }
            """,
            Dialect.JAVA,
        )
        assertEquals("640 480 true", printed(out).first())
    }

    @Test fun structsAreThereOnceDeclared() {
        val out = c(
            """
            struct P { int x = 4; };
            P one;
            P many[3];
            void setup() {
              many[1].x = 9;
              static P kept;
              println(one.x + many[0].x + many[1].x + many[2].x + kept.x);
              exit();
            }
            """,
            Dialect.ARDUINO,
        )
        assertEquals("25", out.trim())
    }

    @Test fun exceptionsSayTheirMessage() {
        val out = c(
            """
            public class Main {
                public static void main(String[] args) {
                    try { throw new IllegalStateException("no"); } catch (Exception e) { System.out.println(e.getMessage()); }
                }
            }
            """,
            Dialect.JAVA,
        )
        assertEquals("no", out.trim())
    }

    private fun printed(out: String) = out.lines().filter { it.isNotEmpty() }
}

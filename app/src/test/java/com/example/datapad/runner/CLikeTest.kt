package com.example.datapad.runner

import com.example.datapad.code.Dialect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CLikeTest {

    private fun run(source: String, d: Dialect = Dialect.ARDUINO, typed: String = "", rig: Rig = Rig(typed)): String {
        CLike(rig.env, d).run(source.trimIndent())
        return rig.screen()
    }

    private fun java(source: String, typed: String = "") = run(source, Dialect.JAVA, typed)

    private fun error(source: String, d: Dialect = Dialect.ARDUINO): String = try {
        CLike(Rig().env, d).run(source)
        "no error"
    } catch (e: RunError) {
        e.message!!
    }

    @Test fun sketchWithGlobalsArraysAndFunctions() {
        val out = run(
            """
            #define N 5
            const int W = 3;
            int grid[W];
            int values[N] = {5, 3, 1, 4, 2};
            long total = 0;
            int rounds;

            void sort(int a[], int n) {
              for (int i = 0; i < n; i++)
                for (int j = 0; j < n - 1 - i; j++)
                  if (a[j] > a[j + 1]) { int t = a[j]; a[j] = a[j + 1]; a[j + 1] = t; }
            }

            void setup() {
              Serial.begin(9600);
              sort(values, N);
              for (int v : values) total += v;
              Serial.print("SUM ");
              Serial.println(total);
              Serial.println(values[0] * 10 + values[4]);
              Serial.println(sizeof(grid) / sizeof(grid[0]));
              Serial.println(7 / 2);
              Serial.println(7 / 2.0);
              Serial.println(255, HEX);
            }

            void loop() {
              if (++rounds > 2) exit();
              Serial.print(rounds);
            }
            """,
        )
        assertEquals("SUM 15\n15\n3\n3\n3.50\nFF\n12", out)
    }

    @Test fun stringsSwitchAndCompoundAssignment() {
        val out = run(
            """
            void setup() {
              String s = "Charge " + String(18) + "%";
              println(strtoint(s));
              s.toUpperCase();
              println(s);
              char c = 'a';
              c += 2;
              println(c);
              int a[3];
              int i = 0;
              a[i++] += 5;
              println(String(a[0]) + "," + i);
              switch (c) {
                case 'a': println("A");
                case 'c': println("C");
                case 'd': println("D"); break;
                default: println("?");
              }
              static int kept;
              byte b = 300;
              println(b);
              println(c > 'b' ? "yes" : "no");
              unsigned long big = 100000 * 3L;
              println(big);
            }
            void loop() { exit(); }
            """,
        )
        assertEquals("18\nCHARGE 18%\nc\n5,1\nC\nD\n44\nyes\n300000", out)
    }

    @Test fun structsAndRecursion() {
        val out = run(
            """
            struct Dot { int x; int y; };
            Dot d = {3, 4};
            Dot list[2];
            int fact(int n) { return n < 2 ? 1 : n * fact(n - 1); }
            void setup() {
              println(d.x * d.y);
              println(fact(6));
              int grid[4][3];
              grid[3][2] = 7;
              println(grid[3][2] + grid[0][0]);
              exit();
            }
            """,
        )
        assertEquals("12\n720\n7", out)
    }

    @Test fun javaClassesAndInheritance() {
        val out = java(
            """
            import java.util.Random;

            public class Main {
                static abstract class Shape {
                    protected String name;
                    Shape(String name) { this.name = name; }
                    int area() { return 0; }
                    String describe() { return name + " " + area(); }
                }
                static class Square extends Shape {
                    private final int side;
                    Square(int side) { super("square"); this.side = side; }
                    int area() { return side * side; }
                }
                static int count = 0;

                public static void main(String[] args) {
                    Shape s = new Square(4);
                    System.out.println(s.describe());
                    StringBuilder b = new StringBuilder();
                    for (int i = 0; i < 4; i++) b.append(i);
                    System.out.println(b.reverse().toString());
                    String[] parts = "a,b,c".split(",");
                    System.out.println(parts.length + parts[1].toUpperCase());
                    try {
                        int[] x = new int[2];
                        x[5] = 1;
                    } catch (Exception e) {
                        System.out.println("caught " + e);
                    }
                    Random r = new Random(1);
                    int n = r.nextInt(10);
                    System.out.println(n >= 0 && n < 10);
                    System.out.println(1.0 / 4);
                    Main.count += Integer.parseInt("42");
                    System.out.println(Math.max(count, 7));
                }
            }
            """,
        )
        assertEquals("square 16\n3210\n3B\ncaught INDEX 5 OUT OF RANGE\ntrue\n0.25\n42", out)
    }

    @Test fun midletPaintsAndHearsKeys() {
        val rig = Rig()
        rig.env.type("x")
        run(
            """
            import javax.microedition.midlet.*;
            import javax.microedition.lcdui.*;

            public class Game extends MIDlet {
                public void startApp() {
                    Board board = new Board(this);
                    Display.getDisplay(this).setCurrent(board);
                    new Thread(board).start();
                }
                public void pauseApp() {}
                public void destroyApp(boolean u) {}
            }

            class Board extends Canvas implements Runnable {
                private Game game;
                private char last = '-';
                Board(Game g) { game = g; }
                public void run() {
                    for (int i = 0; i < 3; i++) Thread.sleep(5);
                    System.out.println("key " + last);
                    game.notifyDestroyed();
                }
                protected void paint(Graphics g) {
                    g.setColor(255, 255, 255);
                    g.fillRect(600, 460, 10, 10);
                    g.drawString("P", 300, 300, Graphics.TOP | Graphics.LEFT);
                }
                protected void keyPressed(int code) { last = (char) code; repaint(); }
            }
            """,
            Dialect.JAVA,
            rig = rig,
        )
        assertTrue(rig.screen().startsWith("key x"))
        assertEquals(15, rig.machine.point(605, 465))
    }

    @Test fun messagesBetweenAreas() {
        val rig = Rig()
        rig.mail["area2/charge"] = ArrayDeque(listOf("Charge 18% "))
        val out = run(
            """
            void setup() {
              String[] areas = getareas("battery");
              println(areas.length + " " + areas[0]);
              println(getvalue(areas[0], "level"));
              println(strtoint(receivemessage("area2", "charge")) + 1);
              sendmessage("area3", "text", 5);
              println(myarea());
              exit();
            }
            """,
            rig = rig,
        )
        assertEquals("2 area2\n87\n19\narea1", out)
        assertEquals(listOf("area3/text=5"), rig.sent)
    }

    @Test fun inputAndDrive() {
        val out = run(
            """
            void setup() {
              print("NAME? ");
              String n = Serial.readString();
              writeFile("a.txt", "HI " + n);
              appendFile("a.txt", "!");
              println(readFile("A.TXT"));
              println(listFiles().length);
              exit();
            }
            """,
            typed = "BOB\n",
        )
        assertEquals("NAME? BOB\nHI BOB!\n1", out)
    }

    @Test fun errorsNameTheLine() {
        assertEquals("DIVISION BY ZERO IN LINE 2", error("void setup() {\n int a = 1 / 0;\n}\nvoid loop() {}"))
        assertEquals("nope IS NOT DECLARED IN LINE 1", error("void setup() { nope = 1; }"))
        assertTrue(error("void setup() { int a = ; }").endsWith("IN LINE 1"))
        assertTrue(error("void setup() { setup(); }").startsWith("TOO DEEP"))
        assertTrue(error("int huge[10000000]; void setup() {}").startsWith("OUT OF MEMORY"))
        assertTrue(error("class A {}", Dialect.JAVA).startsWith("NO main()"))
    }

    @Test(timeout = 5000) fun stopEndsAnEndlessLoop() {
        val rig = Rig()
        val t = Thread {
            Thread.sleep(200)
            rig.env.stop()
        }
        t.start()
        try {
            run("void setup() {} void loop() { }", rig = rig)
        } catch (_: Halt) {
        }
        t.join()
    }
}

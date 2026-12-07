# Micro Java

Files `.java`. A small Java in the style of old phones (MIDP). Read 0-Runner.md,
and 6-ArduinoC.md: every function listed there (screen, input, sound, sensors,
drive, messages) can be called from Java too.

## Two kinds of program

A console program:

    public class Main {
        public static void main(String[] args) {
            System.out.println("HELLO");
        }
    }

A MIDlet with a screen of its own:

    public class Game extends MIDlet {
        public void startApp() {
            Display.getDisplay(this).setCurrent(new Board());
        }
    }

    class Board extends Canvas {
        protected void paint(Graphics g) { g.drawString("HI", 10, 10, 0); }
        protected void keyPressed(int key) { repaint(); }
        protected void pointerPressed(int x, int y) { }
        protected void pointerDragged(int x, int y) { }
        protected void pointerReleased(int x, int y) { }
    }

`repaint()` paints at once. Key and pointer methods are called while the program
waits: after `startApp` returns, or during `Thread.sleep` in a game loop. A game
loop may be written as `new Thread(this).start()` with a `run()` method; it
begins when `startApp` has returned. There is only one thread: `run()` takes
turns with the events by sleeping.

`notifyDestroyed()` or `System.exit(0)` ends the program.

## The language

* Types: `boolean byte char short int long float double String`, arrays,
  classes with fields, methods, constructors, `extends`, `super`, overriding,
  `static`, `final`, `enum` of constants, `instanceof`.
* `if for while do switch break continue return`, `for (int v : array)`,
  `try / catch / finally`, `throw`. A caught exception is its message, a text.
* Integer arithmetic wraps and divides as in Java.
* Strings compare by content with `==` as well as `equals`.
* **Not supported:** generics, collections, lambdas, anonymous classes,
  interfaces as types (`implements` is accepted and ignored). Nested classes
  behave as static ones. Methods are told apart by name and argument count only.
  `import` and `package` are ignored.

## Library

    System.out.print / println        System.currentTimeMillis()
    System.arraycopy                  System.exit
    Thread.sleep(ms)
    Math.abs max min sqrt pow sin cos tan atan atan2 floor ceil round
         random() toRadians toDegrees hypot PI E
    Integer.parseInt  Integer.toString  Integer.toHexString  Integer.MAX_VALUE
    Long.parseLong    Double.parseDouble    String.valueOf
    Character.isDigit isLetter isUpperCase toUpperCase toLowerCase
    String: length charAt substring indexOf lastIndexOf equals equalsIgnoreCase
         compareTo startsWith endsWith contains isEmpty concat toUpperCase
         toLowerCase trim replace split
    StringBuffer / StringBuilder: append insert deleteCharAt setCharAt
         setLength reverse length charAt toString
    Random: nextInt() nextInt(n) nextDouble() nextBoolean() setSeed(n)

## Graphics (in paint)

    g.setColor(r, g, b)   g.setColor(0xRRGGBB)    // the nearest of the 256
    g.setPaletteColor(n)  g.setGrayScale(v)       // setPaletteColor is ours
    g.drawLine(x1, y1, x2, y2)
    g.drawRect(x, y, w, h)    g.fillRect(x, y, w, h)
    g.drawArc(x, y, w, h, start, sweep)   g.fillArc(...)   // degrees
    g.fillTriangle(x1, y1, x2, y2, x3, y3)
    g.drawString(s, x, y, anchor)   g.drawChar(c, x, y, anchor)
    g.translate(dx, dy)

Anchors: `Graphics.TOP BOTTOM BASELINE VCENTER` with `LEFT RIGHT HCENTER`,
joined by `|`. The canvas is `getWidth()` 640 by `getHeight()` 480.

## Keys

`getGameAction(key)` gives `Canvas.UP DOWN LEFT RIGHT FIRE` for the arrows,
2 4 6 8 5, Enter and space.

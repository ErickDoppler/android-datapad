# Arduino C

Files `.ino` (also `.pde`, `.c`, `.cpp`). Read 0-Runner.md for the screen,
memory, keys, drive, messages and sound.

A sketch has `setup()`, run once, and `loop()`, run again and again until
stopped (or `exit()`). A C program with `main()` works too.

## The language

* Types: `void bool boolean byte char short int long float double String`,
  `unsigned`, `uint8_t` and friends, arrays (any number of dimensions),
  `struct`, `class` with fields, methods and constructors, `enum`.
* Sizes: `int` is 32 bits here (not 16), `long` 64, `float` and `double` are the
  same. `byte` is 0-255. `unsigned` is otherwise ignored.
* A `struct` or `class` variable is there as soon as it is declared, but
  assigning or passing it shares the one object instead of copying it.
* `#define NAME value` (no macros with arguments). `#include` is ignored.
* `const`, `static` (also inside functions), `PROGMEM`.
* Operators as in C, including `?:`, `++ --`, `+= <<=`, `sizeof`, casts
  `(int)x` and `int(x)`.
* `if for while do switch break continue return`, `for (int v : array)`.
* Functions may be used before they are written. Two functions may share a name
  if they take a different number of arguments.
* Integers divide as integers; dividing by zero stops the program.
* **Not supported:** pointers (except `char*` for a string), references,
  templates, function pointers, `goto`, `printf`, libraries.

## Printing

    Serial.begin(9600);            // does nothing, but harmless
    Serial.print(x); Serial.println("text");
    Serial.println(f, 3);          // decimals (2 by default)
    Serial.println(n, HEX);        // DEC HEX OCT BIN
    print(...) println(...)        // the same

## Strings

`String` joins with `+` (numbers too), compares with `== < >`, and has
`length charAt substring indexOf lastIndexOf equals equalsIgnoreCase compareTo
startsWith endsWith contains isEmpty concat toUpperCase toLowerCase trim
replace split toInt toFloat`. As on Arduino, `toUpperCase`, `toLowerCase`,
`trim`, `replace` and `concat` change the string itself. `s[i]` reads a
character. `String(3.14159, 3)`.

## Screen

Colours are numbers 0-255; BLACK BLUE GREEN CYAN RED MAGENTA BROWN LIGHTGRAY
DARKGRAY LIGHTBLUE LIGHTGREEN LIGHTCYAN LIGHTRED PINK YELLOW WHITE are 0-15.
Where `c` is optional the current colour is used.

    cls()  cls(c)         color(ink)  color(ink, paper)      background(c)
    pset(x, y, c)         point(x, y)
    line(x1, y1, x2, y2, c)
    rect(x, y, w, h, c)           fillRect(x, y, w, h, c)
    circle(x, y, r, c)            fillCircle(x, y, r, c)
    ellipse(x, y, rx, ry, c)      fillEllipse(x, y, rx, ry, c)
    paint(x, y, c, border)        // flood fill
    text(x, y, value, ink, paper) // at a point; without paper it is see-through
    locate(row, column)           // where print goes, from 0
    palette(n, r, g, b)           resetPalette()      rgb(r, g, b)
    drawPage(p)   showPage(p)     copyPage(from, to)
    poke(address, byte)           peek(address)

## Time, numbers

    delay(ms)   delayMicroseconds(us)   millis()   micros()
    random(max)  random(min, max)  randomSeed(n)      // max not included
    abs min max constrain map sq sqrt pow exp log log10
    sin cos tan asin acos atan atan2 floor ceil round radians degrees
    PI  TWO_PI  HALF_PI

## Input

    int k = key();          // next key, 0 if none
    int k = readKey();      // waits
    String s = readLine();  // a typed line
    Serial.available()  Serial.read()  Serial.readString()  Serial.parseInt()
    KEY_UP KEY_DOWN KEY_LEFT KEY_RIGHT KEY_ENTER KEY_BACKSPACE KEY_ESCAPE
    touched()  touchX()  touchY()

## Sound and sensors

    tone(hz, ms)              // plays and waits
    tone(hz, ms, "sine")
    tone(pin, hz, ms)         // Arduino's form: starts and goes on
    noTone()
    play("T120 O4 L8 CDEFG")
    float h = sensor("heading");

`pinMode`, `digitalWrite`, `analogWrite` do nothing and `digitalRead`,
`analogRead` give 0: there are no pins.

## Drive

    writeFile(name, text)  appendFile(name, text)  readFile(name)
    fileExists(name)  deleteFile(name)  mkdir(name)  listFiles()  // String[]

## Messages

    String[] a = getareas("battery");     // a.length of them
    String v = getvalue(a[0], "level");
    sendmessage("area2", "note", 42);     // anything is sent as text
    String m = receivemessage("area2", "note");
    if (listenmessage("area2", 5)) { }    // wait up to 5 seconds
    myarea()   strtoint(m)   strtofloat(m)

## Example

    int x = 20, dx = 4;
    void setup() { cls(BLACK); }
    void loop() {
      fillCircle(x, 240, 15, BLACK);
      x += dx;
      if (x > 620 || x < 20) { dx = -dx; tone(440, 20); }
      fillCircle(x, 240, 15, YELLOW);
      delay(15);
    }

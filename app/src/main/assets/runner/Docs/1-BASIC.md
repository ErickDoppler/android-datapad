# BASIC: what all four dialects share

Read 0-Runner.md for the screen, memory, keys, drive, messages and sound.

## How the dialect is chosen

From what the program says:

| Dialect | The file contains |
|---------|-------------------|
| C64 | `PRINT CHR$(147)`, `SYS nnnn`, or POKE / PEEK of a 5xxxx address |
| ZX | a numbered line using PAPER, INK, BORDER, BRIGHT, FLASH, GO TO, GO SUB, RANDOMIZE USR or PAUSE 0 |
| Turbo | `SUB name` or `END SUB` |
| Microsoft | anything else |

Every statement below works in all four unless it says otherwise.

## Lines

* Line numbers are optional. Statements on one line are separated by `:`.
* A label is a name followed by `:` at the start of a line (not C64, not ZX).
* Comments: `REM ...`, and `' ...` (not C64, not ZX).
* Names and keywords ignore case. The whole name counts.

## Values

* Numbers are 64 bit floating point. `name%` or `AS INTEGER` rounds on assignment.
* `name$` holds a string, up to about a million characters.
* Constants: `12  1.5  2E3  &HFF  &O17  &B1010  "text"`. A string cannot contain `"`; use CHR$(34).
* Truth: a comparison gives -1 for true (ZX: 1) and 0 for false.

## Operators, strongest first

`^` , unary `-` , `* /` , `\` (whole division) , `MOD` , `+ -` ,
`= <> < > <= >=` , `NOT` , `AND` , `OR XOR`

`+` joins strings. AND, OR, XOR, NOT work on bits (ZX: see 5-Spectrum.md).

## Variables and arrays

    LET A = 5        ' LET is optional
    DIM B(10)        ' elements 0 to 10 (ZX: 1 to 10)
    DIM G(7, 7), N$(20)
    SWAP A, B(1)
    CONST WIDE = 640
    CLEAR            ' or CLR: forget all variables

An array used without DIM has ten of each dimension. REDIM makes it anew.

## Control

    IF X > 0 THEN PRINT "UP" ELSE PRINT "DOWN"
    IF X > 0 THEN 100            ' jump to line 100

    IF X > 0 THEN
      ...
    ELSEIF X = 0 THEN
      ...
    ELSE
      ...
    END IF

    FOR I = 10 TO 1 STEP -1 : NEXT I
    WHILE X < 10 : X = X + 1 : WEND
    DO WHILE X < 10 ... LOOP
    DO ... LOOP UNTIL X = 10
    EXIT FOR / EXIT DO / EXIT WHILE

    SELECT CASE N
      CASE 1
      CASE 2, 3
      CASE 4 TO 9
      CASE IS > 100
      CASE ELSE
    END SELECT

    GOTO 100        GOSUB 200 ... RETURN
    ON K GOTO 100, 200, 300     ON K GOSUB first, second
    END             STOP        RUN

## Subroutines and functions

    SUB Hello(N$, TIMES)
      FOR I = 1 TO TIMES : PRINT "HELLO "; N$ : NEXT I
    END SUB

    FUNCTION Area(R)
      Area = PI * R * R
    END FUNCTION

    Hello "YOU", 3          ' or CALL Hello("YOU", 3)
    PRINT Area(2)

* Variables inside are local. To use a program variable declare it `SHARED name`
  inside, or `DIM SHARED name` outside. CONSTs are seen everywhere.
* A bare variable passed as an argument can be changed by the routine; an
  expression cannot. Arrays are passed as `name()`.
* `EXIT SUB`, `EXIT FUNCTION` leave early. Routines may call themselves.
* One line functions: `DEF FNS(X) = X * X`, then `FNS(3)`.
* STATIC, TYPE and ON ERROR are not supported.

## DATA

    DATA 1, 2, 3, "four", FIVE
    READ A, B, C, D$, E$
    RESTORE            ' or RESTORE 100 / RESTORE label

## Printing and input

    PRINT "A"; 1, 2          ' ; joins, , moves to the next column
    PRINT TAB(20); "HERE"; SPC(3); "THERE"
    PRINT AT row, col; "X"   ' from 0
    PRINT USING "###.##"; N  ' & prints a string, ! its first letter
    ?  is short for PRINT
    CLS
    LOCATE row, column       ' from 1
    COLOR ink, paper         ' 0 to 255
    INPUT "NAME"; N$         ' INPUT "NAME: ", N$ prints no ?
    LINE INPUT "> "; L$      ' the whole line, commas and all
    K$ = INKEY$              ' the next key, "" if none (does not wait)
    GET K$                   ' the same as a statement
    SLEEP                    ' wait for a key

Outside ZX a number prints with a space before (or its minus) and after.

## Graphics

    PSET (x, y), c                PRESET (x, y)
    LINE (x1, y1)-(x2, y2), c     LINE -(x, y), c
    LINE (x1, y1)-(x2, y2), c, B  ' box
    LINE (x1, y1)-(x2, y2), c, BF ' filled box
    CIRCLE (x, y), r, c
    CIRCLE (x, y), r, c, , , aspect    ' aspect = height / width
    CIRCLE (x, y), r, c, , , , F       ' filled
    PAINT (x, y), c, border       ' fill up to the border colour
    STEP (dx, dy)                 ' a point counted from the last one
    POINT(x, y)                   ' the colour there, -1 off screen
    RGB(r, g, b)                  ' the nearest colour number, parts 0-255
    PALETTE n, r, g, b            ' redefine colour n
    PALETTE                       ' the VGA colours again
    DRAWPAGE p     SHOWPAGE p     PCOPY from, to     ' pages 0, 1, 2
    SCREEN 0, , draw, show        ' the same, Microsoft's way
    POKE address, byte            PEEK(address)

## Time and sound

    DELAY seconds          SLEEP seconds
    PAUSE n                ' n fiftieths of a second; PAUSE 0 waits for a key
    TIMER                  ' seconds since midnight
    TI                     ' 60ths of a second since the start
    TIME$  DATE$  TI$
    BEEP                   ' a short beep
    BEEP seconds, semitone ' semitones above middle C
    SOUND hz, ticks        ' 18.2 ticks to the second
    TONE hz, ms, "sine"    ' the wave may be left out
    PLAY "T120 O4 L8 CDEFG4"

Sound commands wait until the note has ended.

## Numbers

    ABS INT FIX CINT SGN SQR SIN COS TAN ATN ASN ACS LOG LN EXP
    MIN(a, b)  MAX(a, b)  PI
    RND            ' 0 up to 1     RND(0) repeats the last
    RANDOMIZE      ' a new sequence; RANDOMIZE n gives a chosen one

Angles are in radians. INT rounds down; FIX cuts towards zero.

## Strings

    LEN(s$)  LEFT$(s$, n)  RIGHT$(s$, n)  MID$(s$, from, n)
    s$(2 TO 4)                      ' part of a string
    INSTR(s$, part$)  INSTR(from, s$, part$)
    CHR$(n)  ASC(s$)  STR$(n)  VAL(s$)
    UCASE$ LCASE$ LTRIM$ RTRIM$ TRIM$
    SPACE$(n)  STRING$(n, c$)  HEX$(n)  OCT$(n)  BIN$(n)
    STRTOINT(s$)  STRTOFLOAT(s$)    ' the first number in the text

## Touch and sensors

    IF TOUCH THEN X = TOUCHX : Y = TOUCHY
    H = SENSOR("heading")

## Files (on the program's own drive)

    OPEN "notes.txt" FOR OUTPUT AS #1     ' or INPUT, APPEND
    PRINT #1, "text"          WRITE #1, "A", 5
    INPUT #1, A$, N           LINE INPUT #1, L$      GET #1, C$
    CLOSE #1                  CLOSE
    EOF(1)  LOF(1)  EXISTS("notes.txt")
    MKDIR "dir"    KILL "file"    NAME "old" AS "new"

## Messages

    N = GETAREAS("battery", A$)       ' fills A$(1) ... A$(N)
    V$ = GETVALUE$(A$(1), "level")
    SENDMESSAGE "area2", "note", "HI"
    M$ = RECEIVEMESSAGE$("area2", "note")
    IF LISTENMESSAGE("area2", 5) THEN ...     ' wait up to 5 seconds
    PRINT MYAREA$

## Memory

`FRE(0)` is the free memory in bytes. There is no machine code: SYS and USR
stop the program.

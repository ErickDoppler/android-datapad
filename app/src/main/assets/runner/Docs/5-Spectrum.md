# ZX Spectrum style

To be taken for ZX, use at least one of PAPER, INK, BORDER, BRIGHT, FLASH,
GO TO, GO SUB, RANDOMIZE USR or PAUSE 0 on a numbered line. 1-BASIC.md applies,
with these differences.

## Differences

* Functions need no brackets: `INT x`, `CHR$ 65`, `SIN a`. Without brackets a
  function takes only the value right after it: `INT RND*6` is `(INT RND)*6`,
  so write `INT (RND*6)`.
* True is 1. `a AND b` gives a if b is true, else 0 (or ""); NOT and OR give 0
  or 1.
* Arrays start at 1. `DIM a$(10)` is ten strings of any length.
* `a$(3)` is the third letter, `a$(2 TO 4)` a part.
* Numbers print with no spaces round them; PRINT's `,` columns are 16 wide and
  `'` starts a new line.
* `PRINT AT row,col;` counts from 0, rows 0-29, columns 0-79.
* INK and PAPER 0-7 are the Spectrum's colours (black, blue, red, magenta,
  green, cyan, yellow, white); 8-255 are palette numbers. Inside PRINT they last
  for that PRINT only.
* PLOT, DRAW, CIRCLE and POINT count y upwards from the bottom of the screen,
  which is 640 x 480 here (not 256 x 176).

        PLOT x,y        DRAW dx,dy        CIRCLE x,y,r        PLOT INK 2;x,y

* `GO TO` a line that is not there goes to the next one.
* `BEEP seconds, semitones above middle C`. `PAUSE n` waits n/50 s, `PAUSE 0`
  for a key.
* BRIGHT, FLASH, OVER, INVERSE and BORDER are accepted and do nothing.
* No machine code, tape or UDG commands.

## Example

    10 PAPER 1: INK 6: CLS
    20 FOR r=10 TO 200 STEP 10
    30 CIRCLE 320,240,r
    40 BEEP 0.05,r/10
    50 NEXT r
    60 PRINT AT 0,0;"PRESS A KEY": PAUSE 0

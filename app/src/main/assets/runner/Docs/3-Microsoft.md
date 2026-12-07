# Microsoft style (GW-BASIC, QBasic)

This is the dialect a `.bas` file gets when nothing marks it as another. All of
1-BASIC.md applies.

## Points to note

* Whole numbers are rounded to the nearest (`CINT` style), not cut.
* `TAB(n)` counts columns from 1; PRINT's `,` columns are 14 wide.
* Labels and line numbers may both be used.
* `SCREEN mode,,active,visual` switches pages; the mode number is ignored, the
  screen is always 640 x 480 in 256 colours.
* `DEFINT`, `OPTION`, `WIDTH`, `VIEW`, `WINDOW` and `DECLARE` are accepted and
  ignored.
* `OPEN "O",#1,"NAME"` (or "I", "A") works as well as `OPEN ... FOR`.
* Not supported: ON ERROR, TYPE ... END TYPE, STATIC, DRAW strings, arcs in
  CIRCLE, GET / PUT of picture blocks, random access files.

## Example

    SCREEN 12
    CLS
    FOR I = 1 TO 200
      X = INT(RND * 640): Y = INT(RND * 480)
      CIRCLE (X, Y), 5 + INT(RND * 30), 32 + I MOD 24
    NEXT I
    LOCATE 15, 30: COLOR 15: PRINT " PRESS A KEY "
    SLEEP

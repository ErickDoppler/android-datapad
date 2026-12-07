REM THE BLACKWALL - a wall of hostile data that never holds still.
REM Touch it and it pushes back.
RANDOMIZE
FOR I = 0 TO 15
  PALETTE 32 + I, 16 + I * 16, 0, I * 2
NEXT I
CLS
G$ = CHR$(9617) + CHR$(9618) + CHR$(9619) + CHR$(9608) + "01<>/\#$%&"
FOR I = 1 TO 900
  GOSUB CELL
NEXT I
DO
  FOR I = 1 TO 90
    GOSUB CELL
  NEXT I
  REM tears: a thin bright cut that goes dark again
  Y = INT(RND * 480)
  LINE (0, Y)-(639, Y + INT(RND * 3)), 32 + INT(RND * 16), BF
  IF RND < .3 THEN LINE (0, Y)-(639, Y + 6), 0, BF
  REM breathing
  T = T + .15
  PALETTE 32 + 15, 200 + 55 * SIN(T), 20 + 20 * SIN(T), 40
  IF RND < .04 THEN GOSUB FACE
  IF TOUCH THEN GOSUB BREACH
  DELAY .01
LOOP

CELL:
  LOCATE INT(RND * 30) + 1, INT(RND * 79) + 1
  COLOR 32 + INT(RND * RND * 16), 0
  IF RND < .25 THEN
    PRINT HEX$(INT(RND * 256));
  ELSE
    PRINT MID$(G$, INT(RND * LEN(G$)) + 1, 1);
  END IF
RETURN

FACE:
  REM something looks out for a moment
  X = 120 + INT(RND * 400) : Y = 120 + INT(RND * 240)
  CIRCLE (X - 30, Y), 12, 47, , , .4, F
  CIRCLE (X + 30, Y), 12, 47, , , .4, F
  LINE (X - 34, Y + 40)-(X + 34, Y + 44), 44, BF
  TONE 60 + RND * 60, 90, "saw"
RETURN

BREACH:
  X = TOUCHX : Y = TOUCHY
  FOR R = 10 TO 110 STEP 20
    CIRCLE (X, Y), R, 47
    TONE 900 - R * 6, 20, "noise"
  NEXT R
  CIRCLE (X, Y), 100, 0, , , , F
  LOCATE 15, 33 : COLOR 15, 32 + 8 : PRINT " ACCESS DENIED "
  DELAY .4
  COLOR 7, 0
RETURN

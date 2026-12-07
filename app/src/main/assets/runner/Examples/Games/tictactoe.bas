REM Noughts and crosses against the datapad. Touch a square, or type 1-9.
DIM SHARED B(9), L(8, 3)
FOR I = 1 TO 8
  FOR J = 1 TO 3
    READ L(I, J)
  NEXT J
NEXT I
DATA 1,2,3, 4,5,6, 7,8,9, 1,4,7, 2,5,8, 3,6,9, 1,5,9, 3,5,7

SUB Board
  CLS
  FOR I = 1 TO 2
    LINE (170 + I * 100 - 2, 80)-(170 + I * 100 + 2, 380), 7, BF
    LINE (170, 80 + I * 100 - 2)-(470, 80 + I * 100 + 2), 7, BF
  NEXT I
  FOR S = 1 TO 9
    Mark S
  NEXT S
  LOCATE 2, 28 : COLOR 15 : PRINT "NOUGHTS AND CROSSES"
END SUB

SUB Mark(S)
  X = 220 + ((S - 1) MOD 3) * 100
  Y = 130 + ((S - 1) \ 3) * 100
  IF B(S) = 1 THEN
    FOR W = -3 TO 3
      LINE (X - 32 + W, Y - 32)-(X + 32 + W, Y + 32), 11
      LINE (X + 32 + W, Y - 32)-(X - 32 + W, Y + 32), 11
    NEXT W
  ELSEIF B(S) = 4 THEN
    FOR W = 30 TO 36
      CIRCLE (X, Y), W, 12
    NEXT W
  END IF
END SUB

REM A line adds up to 3 for three crosses, 12 for three noughts.
FUNCTION Winner
  Winner = 0
  FOR I = 1 TO 8
    T = B(L(I, 1)) + B(L(I, 2)) + B(L(I, 3))
    IF T = 3 THEN Winner = 1
    IF T = 12 THEN Winner = 4
  NEXT I
END FUNCTION

REM The empty square of a line that adds up to WANT, or 0.
FUNCTION Gap(WANT)
  Gap = 0
  FOR I = 1 TO 8
    T = B(L(I, 1)) + B(L(I, 2)) + B(L(I, 3))
    IF T = WANT THEN
      FOR J = 1 TO 3
        IF B(L(I, J)) = 0 THEN Gap = L(I, J)
      NEXT J
    END IF
  NEXT I
END FUNCTION

FUNCTION Choose
  M = Gap(8)
  IF M = 0 THEN M = Gap(2)
  IF M = 0 AND B(5) = 0 THEN M = 5
  DO WHILE M = 0
    K = INT(RND * 9) + 1
    IF B(K) = 0 THEN M = K
  LOOP
  Choose = M
END FUNCTION

FUNCTION Square
  S = 0
  DO
    K$ = INKEY$
    IF K$ >= "1" AND K$ <= "9" THEN S = VAL(K$)
    IF TOUCH THEN
      X = TOUCHX : Y = TOUCHY
      IF X >= 170 AND X < 470 AND Y >= 80 AND Y < 380 THEN
        S = INT((Y - 80) / 100) * 3 + INT((X - 170) / 100) + 1
      END IF
      DO WHILE TOUCH : DELAY .02 : LOOP
    END IF
    IF S > 0 THEN
      IF B(S) <> 0 THEN S = 0
    END IF
    DELAY .02
  LOOP UNTIL S > 0
  Square = S
END FUNCTION

RANDOMIZE
DO
  FOR I = 1 TO 9 : B(I) = 0 : NEXT I
  Board
  MOVES = 0
  DO
    LOCATE 27, 30 : COLOR 14 : PRINT "YOUR MOVE (X)      "
    S = Square
    B(S) = 1 : Mark S : TONE 660, 60
    MOVES = MOVES + 1
    IF Winner > 0 OR MOVES = 9 THEN EXIT DO
    DELAY .3
    S = Choose
    B(S) = 4 : Mark S : TONE 440, 60
    MOVES = MOVES + 1
  LOOP UNTIL Winner > 0 OR MOVES = 9
  LOCATE 27, 30 : COLOR 15
  W = Winner
  IF W = 1 THEN
    PRINT "YOU WIN!           " : PLAY "T200 L8 CEG>C"
  ELSEIF W = 4 THEN
    PRINT "THE DATAPAD WINS   " : PLAY "T200 L8 GEC<G"
  ELSE
    PRINT "A DRAW             "
  END IF
  LOCATE 29, 28 : PRINT "TOUCH OR PRESS A KEY"
  DO WHILE TOUCH : DELAY .02 : LOOP
  DO : DELAY .02 : LOOP UNTIL TOUCH OR INKEY$ <> ""
  DO WHILE TOUCH : DELAY .02 : LOOP
LOOP

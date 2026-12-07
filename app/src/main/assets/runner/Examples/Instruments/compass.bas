REM Compass. Hold the datapad flat; the red needle points north.
REM Touch to remember the present bearing as your course.
CONST CX = 320, CY = 240, R = 190
COURSE = -1
DO
  H = SENSOR("heading")
  DRAWPAGE P
  CLS
  CIRCLE (CX, CY), R, 7
  CIRCLE (CX, CY), R + 4, 8
  FOR A = 0 TO 345 STEP 15
    T = (A - H) * PI / 180
    S = SIN(T) : C = COS(T)
    IN = R - 10
    IF A MOD 90 = 0 THEN IN = R - 26
    LINE (CX + S * IN, CY - C * IN)-(CX + S * R, CY - C * R), 15
  NEXT A
  FOR I = 0 TO 3
    T = (I * 90 - H) * PI / 180
    LOCATE INT((CY - COS(T) * (R - 45)) / 16) + 1, INT((CX + SIN(T) * (R - 45)) / 8) + 1
    COLOR 15
    IF I = 0 THEN COLOR 12
    PRINT MID$("NESW", I + 1, 1);
  NEXT I
  REM the needle
  T = -H * PI / 180
  S = SIN(T) : C = COS(T)
  FOR W = -8 TO 8 STEP 2
    LINE (CX + C * W, CY + S * W)-(CX + S * 120, CY - C * 120), 12
    LINE (CX + C * W, CY + S * W)-(CX - S * 120, CY + C * 120), 7
  NEXT W
  CIRCLE (CX, CY), 6, 14, , , , F
  REM the lubber line at the top is where you are heading
  LINE (CX - 3, CY - R - 26)-(CX + 3, CY - R - 6), 14, BF
  COLOR 14
  LOCATE 2, 2 : PRINT USING "HEADING ###"; H
  IF COURSE >= 0 THEN
    D = (COURSE - H + 540) MOD 360 - 180
    LOCATE 3, 2 : PRINT USING "COURSE  ###"; COURSE
    LOCATE 4, 2
    IF D > 3 THEN
      PRINT "TURN RIGHT"; INT(D)
    ELSEIF D < -3 THEN
      PRINT "TURN LEFT"; INT(-D)
    ELSE
      PRINT "ON COURSE"
    END IF
  END IF
  SHOWPAGE P
  P = 1 - P
  IF TOUCH THEN COURSE = H
  DELAY .05
LOOP

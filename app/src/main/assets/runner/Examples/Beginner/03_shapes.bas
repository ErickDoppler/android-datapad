REM Drawing. The screen is 640 by 480, 0,0 at the top left, 256 colours.
CLS
LINE (20, 20)-(619, 459), 15, B
LINE (60, 60)-(200, 160), 4, BF
CIRCLE (320, 110), 60, 14
CIRCLE (500, 110), 60, 10, , , , F
LINE (60, 220)-(580, 220), 9
FOR X = 60 TO 580 STEP 20
  LINE (320, 300)-(X, 220), 11
NEXT X
REM Fill a closed shape up to its outline colour.
CIRCLE (320, 380), 50, 13
PAINT (320, 380), 5, 13
REM The first sixty four colours of the palette.
FOR C = 0 TO 63
  LINE (64 + C * 8, 440)-(71 + C * 8, 455), C, BF
NEXT C
LOCATE 2, 4 : PRINT "SHAPES"

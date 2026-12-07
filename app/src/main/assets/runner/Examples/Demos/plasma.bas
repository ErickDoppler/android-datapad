REM Palette plasma: the picture is drawn once, then only the colours turn.
DIM R(255), G(255), B(255)
CLS
FOR I = 0 TO 255
  A = I * PI / 128
  R(I) = 128 + 127 * SIN(A)
  G(I) = 128 + 127 * SIN(A * 2 + 2)
  B(I) = 128 + 127 * SIN(A + 4)
  PALETTE I, R(I), G(I), B(I)
NEXT I
FOR Y = 0 TO 119
  FOR X = 0 TO 159
    V = SIN(X / 13) + SIN(Y / 9) + SIN((X + Y) / 17)
    V = V + SIN(SQR((X - 80) * (X - 80) + (Y - 60) * (Y - 60)) / 8)
    C = (INT(V * 40) + 512) MOD 256
    LINE (X * 4, Y * 4)-(X * 4 + 3, Y * 4 + 3), C, BF
  NEXT X
NEXT Y
DO
  S = (S + 3) MOD 256
  FOR I = 0 TO 255
    J = (I + S) MOD 256
    PALETTE I, R(J), G(J), B(J)
  NEXT I
  DELAY .02
LOOP

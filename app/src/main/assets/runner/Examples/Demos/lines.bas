REM Dancing lines: two ends bounce about, the last forty lines stay lit.
REM Touch the screen to start again with new moves.
CONST KEEP = 40
DIM SHARED P(3), V(3), OLD(KEEP, 3)

SUB Shake
  FOR I = 0 TO 3
    P(I) = INT(RND * 400) + 20
    V(I) = INT(RND * 9) + 4
    IF RND < .5 THEN V(I) = -V(I)
  NEXT I
END SUB

RANDOMIZE
CLS
Shake
DO
  FOR I = 0 TO 3
    M = 639
    IF I MOD 2 = 1 THEN M = 479
    P(I) = P(I) + V(I)
    IF P(I) < 0 OR P(I) > M THEN
      V(I) = -V(I)
      P(I) = P(I) + 2 * V(I)
    END IF
  NEXT I
  LINE (OLD(N, 0), OLD(N, 1))-(OLD(N, 2), OLD(N, 3)), 0
  FOR I = 0 TO 3
    OLD(N, I) = P(I)
  NEXT I
  HUE = (HUE + .25)
  LINE (P(0), P(1))-(P(2), P(3)), 32 + (INT(HUE) MOD 24)
  N = (N + 1) MOD KEEP
  IF TOUCH THEN Shake
  DELAY .02
LOOP

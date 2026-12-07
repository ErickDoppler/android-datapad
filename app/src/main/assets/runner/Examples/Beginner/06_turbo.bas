REM Turbo BASIC style: SUB, FUNCTION, SELECT CASE and arrays.
DIM SHARED SCORE(5)

SUB Banner(T$)
  COLOR 15, 1
  PRINT " "; T$; " "
  COLOR 7, 0
END SUB

FUNCTION Grade$(N)
  SELECT CASE N
    CASE IS >= 90
      Grade$ = "A"
    CASE 75 TO 89
      Grade$ = "B"
    CASE 50 TO 74
      Grade$ = "C"
    CASE ELSE
      Grade$ = "D"
  END SELECT
END FUNCTION

FUNCTION Average(N)
  TOTAL = 0
  FOR I = 1 TO N
    TOTAL = TOTAL + SCORE(I)
  NEXT I
  Average = TOTAL / N
END FUNCTION

CLS
Banner "SCORES"
RANDOMIZE
FOR P = 1 TO 5
  SCORE(P) = INT(RND * 60) + 40
  PRINT "PLAYER"; P; TAB(14); SCORE(P); TAB(22); Grade$(SCORE(P))
NEXT P
PRINT
PRINT USING "AVERAGE ##.#"; Average(5)

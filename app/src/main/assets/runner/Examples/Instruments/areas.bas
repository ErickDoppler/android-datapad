REM A dashboard made from the other areas: what each tool is telling.
CLS
DO
  DRAWPAGE P
  CLS
  COLOR 14 : PRINT "THE OTHER AREAS"; TAB(40); TIME$
  PRINT
  N = GETAREAS("", A$)
  FOR I = 1 TO N
    COLOR 15 : PRINT A$(I); TAB(10);
    COLOR 7
    SHOWN = 0
    FOR J = 1 TO 12
      K$ = KEY$(J)
      V$ = GETVALUE$(A$(I), K$)
      IF V$ <> "" AND SHOWN < 3 THEN
        PRINT K$; "="; LEFT$(V$, 14); "  ";
        SHOWN = SHOWN + 1
      END IF
    NEXT J
    PRINT
  NEXT I
  SHOWPAGE P
  P = 1 - P
  SLEEP 1
LOOP

FUNCTION KEY$(J)
  SELECT CASE J
    CASE 1 : KEY$ = "level"
    CASE 2 : KEY$ = "time"
    CASE 3 : KEY$ = "heading"
    CASE 4 : KEY$ = "tempC"
    CASE 5 : KEY$ = "hPa"
    CASE 6 : KEY$ = "lux"
    CASE 7 : KEY$ = "ramPct"
    CASE 8 : KEY$ = "cpuPct"
    CASE 9 : KEY$ = "text"
    CASE 10 : KEY$ = "title"
    CASE 11 : KEY$ = "state"
    CASE 12 : KEY$ = "program"
  END SELECT
END FUNCTION

REM Talking to the other areas of the desktop.
REM Put a BATTERY tool in one area to see its charge here, and run this
REM program in two areas to watch them greet each other.
CLS
PRINT "I AM "; MYAREA$
PRINT
N = GETAREAS("battery", B$)
IF N = 0 THEN
  PRINT "NO BATTERY TOOL ON THE DESKTOP"
ELSE
  PRINT "BATTERY IN "; B$(1); ": "; GETVALUE$(B$(1), "level"); "%"
  C = STRTOINT(RECEIVEMESSAGE$(B$(1), "level"))
  IF C < 20 THEN PRINT "CHARGE ME SOON"
END IF
PRINT
PRINT "WAITING FOR OTHER PROGRAMS..."
DO
  N = GETAREAS("runner", R$)
  FOR I = 1 TO N
    IF R$(I) <> MYAREA$ THEN
      SENDMESSAGE R$(I), "hello", "HELLO FROM " + MYAREA$ + " AT " + TIME$
      M$ = RECEIVEMESSAGE$(R$(I), "hello")
      IF M$ <> "" THEN PRINT M$
    END IF
  NEXT I
  SLEEP 2
LOOP

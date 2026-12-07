REM Files go to this program's own drive in memory. Use BROWSE DRIVE in
REM the area menu to copy them out. They are gone when another program is
REM opened here.
CLS
OPEN "notes.txt" FOR OUTPUT AS #1
FOR I = 1 TO 5
  PRINT #1, "NOTE NUMBER"; I
NEXT I
CLOSE #1

OPEN "notes.txt" FOR APPEND AS #1
PRINT #1, "WRITTEN AT "; TIME$
CLOSE #1

PRINT "THE FILE SAYS:"
OPEN "notes.txt" FOR INPUT AS #1
DO WHILE NOT EOF(1)
  LINE INPUT #1, L$
  PRINT "  "; L$
LOOP
CLOSE #1
PRINT
PRINT "NOW TRY: BROWSE DRIVE"

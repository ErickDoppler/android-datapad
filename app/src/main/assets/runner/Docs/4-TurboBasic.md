# Turbo BASIC style

A `.bas` file with `SUB name` or `END SUB` is taken for Turbo BASIC. It is the
same as the Microsoft style (see 1-BASIC.md and 3-Microsoft.md), written in the
structured way: SUB, FUNCTION, SELECT CASE, DO ... LOOP.

## Structure

    DIM SHARED TOTAL

    SUB Add(N)
      TOTAL = TOTAL + N
    END SUB

    FUNCTION Fact(N)
      IF N < 2 THEN
        Fact = 1
      ELSE
        Fact = N * Fact(N - 1)
      END IF
    END FUNCTION

    FOR I = 1 TO 10 : Add I : NEXT I
    PRINT TOTAL, Fact(6)

Routines may be written after the code that calls them.

Not supported: STATIC, TYPE, units and `$` metacommands, inline assembler,
64 bit and fixed point types.

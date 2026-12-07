package com.example.datapad.code

/** The words each dialect knows. BASIC's are kept in capitals; case does not matter there. */
class Words private constructor(private val map: Map<String, Token>) {

    fun kind(word: String): Token? = map[word]

    private val longest = map.keys.maxOf { it.length }

    /** The longest word beginning at [from], for Commodore's run-together text. */
    fun at(s: CharSequence, from: Int): String? {
        val b = StringBuilder()
        var found: String? = null
        var i = from
        while (i < s.length && b.length < longest) {
            b.append(s[i].uppercaseChar())
            i++
            val word = b.toString()
            if (word in map) found = word
        }
        return found
    }

    companion object {
        private fun words(keywords: String, functions: String = "", types: String = "", constants: String = ""): Words {
            val map = HashMap<String, Token>()
            fun put(list: String, token: Token) {
                for (w in list.split(' ', '\n')) if (w.isNotEmpty()) map[w] = token
            }
            put(keywords, Token.KEYWORD)
            put(functions, Token.FUNCTION)
            put(types, Token.TYPE)
            put(constants, Token.NUMBER)
            return Words(map)
        }

        private val c64 by lazy {
            words(
                """END FOR NEXT DATA INPUT# INPUT DIM READ LET GOTO RUN IF RESTORE GOSUB RETURN REM STOP ON WAIT
                LOAD SAVE VERIFY DEF POKE PRINT# PRINT CONT LIST CLR CMD SYS OPEN CLOSE GET NEW TO FN THEN NOT STEP
                AND OR GO""",
                "TAB( SPC( SGN INT ABS USR FRE POS SQR RND LOG EXP COS SIN TAN ATN PEEK LEN STR$ VAL ASC CHR$ LEFT$ RIGHT$ MID$",
                constants = "ST TI TI$",
            )
        }

        private const val MS_KEYWORDS =
            """AUTO BEEP BLOAD BSAVE CALL CHAIN CHDIR CIRCLE CLEAR CLOSE CLS COLOR COM COMMON CONT DATA DEF DEFDBL DEFINT
            DEFSNG DEFSTR DELETE DIM DRAW EDIT ELSE END ENVIRON ERASE ERROR FIELD FILES FOR GET GOSUB GOTO IF INPUT KEY
            KILL LET LINE LIST LLIST LOAD LOCATE LPRINT LSET MERGE MKDIR NAME NEW NEXT OFF ON OPEN OPTION BASE OUT PAINT
            PALETTE PCOPY PEN PLAY POKE PRESET PRINT PSET PUT RANDOMIZE READ REM RENUM RESET RESTORE RESUME RETURN RMDIR
            RSET RUN SAVE SCREEN SHELL SOUND STEP STOP STRIG SWAP SYSTEM THEN TO TROFF TRON UNLOCK LOCK USING VIEW WAIT
            WEND WHILE WIDTH WINDOW WRITE AS APPEND OUTPUT RANDOM ACCESS AND OR NOT XOR EQV IMP MOD"""

        private const val MS_FUNCTIONS =
            """ABS ASC ATN CDBL CHR$ CINT COS CSNG CSRLIN CVD CVI CVS DATE$ ENVIRON$ EOF ERL ERR EXP FIX FRE HEX$ INKEY$
            INP INPUT$ INSTR INT IOCTL$ LEFT$ LEN LOC LOF LOG LPOS MID$ MKD$ MKI$ MKS$ OCT$ PEEK PLAY PMAP POINT POS
            RIGHT$ RND SCREEN SGN SIN SPACE$ SPC SQR STR$ STRING$ TAB TAN TIME$ TIMER USR VAL VARPTR VARPTR$"""

        private val ms by lazy { words(MS_KEYWORDS, MS_FUNCTIONS) }

        private val tb by lazy {
            words(
                "$MS_KEYWORDS " + """SUB FUNCTION DECLARE LOCAL SHARED STATIC DYNAMIC EXIT SELECT CASE IS DO LOOP UNTIL
                ELSEIF INCR DECR ARRAY SORT INSERT SCAN CONST TYPE REDIM SEEK BYVAL MEMSET INLINE EVENT ITERATE""",
                "$MS_FUNCTIONS " + """UCASE$ LCASE$ LTRIM$ RTRIM$ LBOUND UBOUND MAX MIN CEIL CVL MKL$ BIN$ MEMORY$
                COMMAND$ CVMS CVMD MKMS$ MKMD$ EXP2 EXP10 LOG2 LOG10 CLNG FREEFILE""",
                "INTEGER LONG SINGLE DOUBLE STRING",
            )
        }

        private val zx by lazy {
            words(
                """DEF FN CAT FORMAT MOVE ERASE OPEN CLOSE MERGE VERIFY BEEP CIRCLE INK PAPER FLASH BRIGHT INVERSE OVER OUT
                LPRINT LLIST STOP READ DATA RESTORE NEW BORDER CONTINUE DIM REM FOR GO TO SUB GOTO GOSUB INPUT LOAD LIST
                LET PAUSE NEXT POKE PRINT PLOT RUN SAVE RANDOMIZE RANDOMISE IF CLS DRAW CLEAR RETURN COPY THEN STEP OR
                AND NOT LINE AT TAB""",
                """RND INKEY$ PI SCREEN$ ATTR VAL$ CODE VAL LEN SIN COS TAN ASN ACS ATN LN EXP INT SQR SGN ABS PEEK IN
                USR STR$ CHR$ BIN POINT""",
            )
        }

        private val arduino by lazy {
            words(
                """if else for while do switch case default break continue return goto sizeof typedef struct union enum
                class public private protected virtual new delete this const static volatile extern inline register
                namespace using template operator friend try catch throw auto""",
                """setup loop pinMode digitalWrite digitalRead analogRead analogWrite analogReference tone noTone shiftOut
                shiftIn pulseIn millis micros delay delayMicroseconds map constrain min max abs pow sqrt sin cos tan
                random randomSeed bitRead bitWrite bitSet bitClear bit lowByte highByte attachInterrupt detachInterrupt
                interrupts noInterrupts Serial Wire SPI EEPROM PROGMEM F""",
                """void bool boolean char byte int short long float double unsigned signed word size_t int8_t int16_t
                int32_t int64_t uint8_t uint16_t uint32_t uint64_t String""",
                "HIGH LOW INPUT OUTPUT INPUT_PULLUP LED_BUILTIN true false NULL nullptr PI",
            )
        }

        private val java by lazy {
            words(
                """abstract assert break case catch class continue default do else enum extends final finally for goto if
                implements import instanceof interface native new package private protected public return static strictfp
                super switch synchronized this throw throws transient try volatile while""",
                """System Math Thread MIDlet Canvas Display Displayable Form Command CommandListener Graphics Image List
                TextBox Alert TextField StringItem Font RecordStore Connector""",
                """boolean byte char short int long float double void String StringBuffer Object Integer Long Boolean
                Character Vector Hashtable Exception Runnable""",
                "true false null",
            )
        }

        fun of(d: Dialect): Words = when (d) {
            Dialect.C64 -> c64
            Dialect.MS -> ms
            Dialect.TB -> tb
            Dialect.ZX -> zx
            Dialect.ARDUINO -> arduino
            Dialect.JAVA -> java
        }
    }
}

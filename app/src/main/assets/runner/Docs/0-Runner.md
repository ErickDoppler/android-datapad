# The runner

One desktop area runs one program. Give an area the BASIC RUNNER tool
(long-press, SELECT TOOL), tap it and pick a file. Examples are in
`DATAPAD FILES/Code/Examples`.

Language manuals:

| File | Language | Files |
|------|----------|-------|
| 1-BASIC.md | What all four BASICs share | `.bas` |
| 2-C64.md | Commodore 64 style | `.bas` |
| 3-Microsoft.md | Microsoft (GW / QBasic) style | `.bas` |
| 4-TurboBasic.md | Turbo BASIC style | `.bas` |
| 5-Spectrum.md | ZX Spectrum style | `.bas` |
| 6-ArduinoC.md | Arduino C | `.ino` `.pde` `.c` `.cpp` |
| 7-MicroJava.md | Micro Java | `.java` |

These are the datapad's own interpreters of those languages, not emulators of
the old machines: there is one screen and one memory map for all of them, no
machine code, and no hardware pins.

## The area menu

| Item | What it does |
|------|--------------|
| OPEN AND RUN | Pick a program and start it |
| RUN | Go on from where it was paused, or start from the top |
| PAUSE | Freeze it where it is |
| STOP | Halt it and go back to the start; the screen stays |
| EDIT | Open the program in the code editor. Save, then STOP and RUN |
| KEYBOARD | Bring up the on-screen keyboard |
| BROWSE DRIVE | The file manager, with the program's drive on the left |
| DUMP RAM | Save the program's memory to a file |
| CLEAR RAM | Stop and wipe memory and screen (not the drive) |
| FONT | The byte table: UTF-8, DOS 866 or WIN 1251 |

A running program keeps running with the screen off. Up to 10 areas may hold
programs at once, each in its own sandbox on its own thread.

## The screen

640 x 480 points, 256 colours, three pages. Point 0,0 is the top left. Text is
80 columns by 30 rows (8 x 16 letters).

Colours are the standard VGA palette to start with:

| Numbers | Colours |
|---------|---------|
| 0-7 | black, blue, green, cyan, red, magenta, brown, light grey |
| 8-15 | dark grey, light blue, light green, light cyan, light red, pink, yellow, white |
| 16-31 | greys, black to white |
| 32-55 | 24 bright hues, starting at blue and going round through red, yellow, green |
| 56-103 | the same hues paler |
| 104-175 | the hues darker |
| 176-247 | the hues darkest |
| 248-255 | black |

Any colour number can be redefined (PALETTE). The change shows at once on
everything drawn in that number, which is how palette animation works.

Pages: you draw on one page and show one page; both start as page 0. Draw on a
hidden page and then show it to animate without flicker.

## Memory

Each program has 16 MB, screen included. POKE and PEEK see it as one row of
bytes:

| Address | Holds |
|---------|-------|
| 0 - 307199 | page 0, one byte a point: address = y * 640 + x |
| 307200 - 614399 | page 1 |
| 614400 - 921599 | page 2 |
| 921600 - 16777215 | free memory |

So `POKE 0, &H1C` puts a light grey point at the top left. Variables, arrays and
strings count against the same 16 MB but have no addresses.

## Keys and touch

A tap on the area gives the program the keyboard (unless it only reads touches;
KEYBOARD in the menu brings it up then). A USB or Bluetooth keyboard works the
same way. Ctrl+C stops the program.

| Key | Code |
|-----|------|
| Enter | 13 |
| Backspace | 8 |
| Up, Down, Left, Right | 17, 18, 19, 20 |
| Escape | 27 |
| Tab | 9 |

Touches are given in screen points (0-639, 0-479). "Touched" is true while a
finger is down, and once after a quick tap that nobody has asked about yet. To
act once per touch, wait for it to be false again.

## The drive

Files a program writes go to its own drive, held in memory. Nothing else can
read it. BROWSE DRIVE copies files out of it or into it. All drives together may
use up to 5 % of the device's memory. Reopening the same program keeps its
drive; opening another one in the area empties it. Names ignore case.

## Talking to other areas

Areas are named "area1", "area2" and so on. All messages are strings.

| What | Meaning |
|------|---------|
| get areas of a type | The areas holding that tool: "battery", "compass", "runner"... "" means all |
| get value (area, name) | The latest value a tool has published, "" if none |
| send message (area, name, value) | To a program: queued in its box. To a tool: given to it as a command |
| receive message (area, name) | The oldest unread message from that program, "" if none. From a tool: its published value |
| listen message (area, seconds) | Wait until that program has sent something |
| my area | This program's own area name |

The spelling of each is in the language manuals. A box keeps the newest 100
messages for each sender and name.

To take a number out of a message use STRTOINT / strtoint: the first number in
the text, sign and decimals kept, everything else ignored. "Charge 18% " is 18.

### What tools publish

| Tool | Names |
|------|-------|
| battery | level charging plug tempC volts |
| clock | time |
| compass | heading upright |
| level | flat x y roll lean |
| gforce | g peak lat lon vert x y z |
| gps | lat lon altM speedKmh accM satsUsed satsSeen gpsWeek tow |
| pressure | hPa altM trend |
| forecast | hPa z forecast |
| humidity | rh tempC dewC |
| light | lux ev |
| magnet | uT x y z |
| weather | tempC feelsC humidity pressureHpa windKmh windFromDeg sky text |
| system | ramPct ramUsedMb cpuPct cpuMHz appCpuPct |
| wifi | networks bestDbm ssid rssi |
| bluetooth | devices bestDbm |
| spectrum, waterfall | peakHz peakDb rmsDb |
| player | role playing track title position duration |
| playlist | tracks |
| keypad | last digits |
| notepad | chars lines |
| serial | connected line rxBytes txBytes |
| zooda | firing hz resonanceHz |
| runner | state program |

A tool publishes only while it is on the desktop and running.

## Sensors

Read the datapad's own sensors by name. A sensor the device lacks reads 0.

| Name | Meaning |
|------|---------|
| ax ay az | acceleration, m/s2: x to the right of the screen, y up, z out of the glass |
| gx gy gz | turning speed, rad/s |
| mx my mz | magnetic field, microtesla |
| pitch roll | degrees, with the datapad held upright before you like a cockpit instrument: its top coming towards you and its right side going down are positive. Lying nearly flat, roll reads 0 |
| heading | degrees from magnetic north that the top of the screen points, held flat |
| light | lux |
| pressure | hPa |
| proximity humidity temperature | where fitted |
| battery | charge, percent |

## Sound

One voice per program. Waves: "sine", "square", "triangle", "saw", "noise".
A tune string (PLAY) is made of notes A to G, with # or + for sharp and - for
flat, then an optional length (4 = quarter) and "." for half as long again;
P or R rests; O sets the octave (0-8), < and > move it; L sets the usual
length; T the tempo (32-255).

## Letters and the byte table

Strings hold Unicode characters. The FONT table says what bytes 128-255 mean
when a program converts between numbers and letters (CHR$, ASC) and when it
reads or writes files on its drive. Program files are read as UTF-8; a file that
is not valid UTF-8 is read with the chosen table (DOS 866 if the table is
UTF-8).

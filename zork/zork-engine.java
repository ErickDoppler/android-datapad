// ZORK I for the datapad's Micro Java.
//
// The game is the original story file from github.com/historicalsource/zork1,
// kept as data at the end of this file. In front of it is a small machine,
// written for this runner, that plays it (the Z-machine, version 3).
//
// Tap the screen for the keyboard. SAVE and RESTORE use the program's own
// drive; BROWSE DRIVE in the area menu copies the saved game out or back.
//
// The story file is under this licence:
/*LICENCE*/

public class ZorkI {
    static final String SAVED = "zork1.sav";
    static final String A2 = " \n0123456789.,!?_#'\"/\\-:()";
    static final String LOWER = "abcdefghijklmnopqrstuvwxyz";
    static final String UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";

    // Memory, the stack and where we are.
    static int[] mem;
    static int[] start;        // the changeable part as it was at the beginning
    static int[] stack = new int[4096];
    static int[] framePc = new int[512];
    static int[] frameLocals = new int[512];
    static int[] frameStore = new int[512];
    static int pc, sp, lp, depth;
    static int globals, objects, words, abbreviations, changeable;
    static int[] op = new int[8];
    static int count;
    static boolean running = true;

    // The screen: words are held back until it is known where they fit.
    static StringBuilder word = new StringBuilder();
    static StringBuilder caught = null;
    static int column = 0;
    static int shown = 0;

    public static void main(String[] args) {
        load();
        color(7, 0);
        cls();
        println();
        pc = pair(6);
        while (running) {
            step();
        }
        flush();
        println();
        println("[THE END]");
    }

    static void load() {
        println("LOADING...");
        int size = 0;
        for (String s : Story.DATA) size += s.length() / 2;
        mem = new int[size];
        int n = 0;
        for (String s : Story.DATA) {
            for (int i = 0; i < s.length(); i += 2) {
                mem[n++] = digit(s.charAt(i)) * 16 + digit(s.charAt(i + 1));
            }
        }
        words = pair(8);
        objects = pair(10);
        globals = pair(12);
        changeable = pair(14);
        abbreviations = pair(24);
        start = new int[changeable];
        System.arraycopy(mem, 0, start, 0, changeable);
    }

    static int digit(char c) {
        return c <= '9' ? c - '0' : c - 'a' + 10;
    }

    // ---------------------------------------------------------------- memory

    static int pair(int a) {
        return mem[a] * 256 + mem[a + 1];
    }

    static void setPair(int a, int v) {
        mem[a] = (v >> 8) & 255;
        mem[a + 1] = v & 255;
    }

    static int signed(int v) {
        return v >= 32768 ? v - 65536 : v;
    }

    static int fetch() {
        int high = mem[pc++];
        return high * 256 + mem[pc++];
    }

    static int readVar(int v) {
        if (v == 0) return stack[--sp];
        if (v < 16) return stack[lp + v - 1];
        return pair(globals + 2 * (v - 16));
    }

    static void writeVar(int v, int x) {
        x = x & 65535;
        if (v == 0) stack[sp++] = x;
        else if (v < 16) stack[lp + v - 1] = x;
        else setPair(globals + 2 * (v - 16), x);
    }

    // An instruction naming a variable works on the top of the stack in place.
    static int look(int v) {
        return v == 0 ? stack[sp - 1] : readVar(v);
    }

    static void put(int v, int x) {
        if (v == 0) stack[sp - 1] = x & 65535;
        else writeVar(v, x);
    }

    // ---------------------------------------------------------- instructions

    static int operand(int type) {
        if (type == 0) return fetch();
        if (type == 1) return mem[pc++];
        return readVar(mem[pc++]);
    }

    static void step() {
        int b = mem[pc++];
        if (b < 128) {
            count = 2;
            op[0] = operand((b & 64) != 0 ? 2 : 1);
            op[1] = operand((b & 32) != 0 ? 2 : 1);
            two(b & 31);
        } else if (b < 192) {
            int type = (b >> 4) & 3;
            if (type == 3) {
                zero(b & 15);
            } else {
                op[0] = operand(type);
                one(b & 15);
            }
        } else {
            int types = mem[pc++];
            count = 0;
            for (int s = 6; s >= 0; s -= 2) {
                int type = (types >> s) & 3;
                if (type == 3) break;
                op[count++] = operand(type);
            }
            if ((b & 32) == 0) two(b & 31);
            else many(b & 31);
        }
    }

    static void store(int x) {
        writeVar(mem[pc++], x);
    }

    static void branch(boolean outcome) {
        int b = mem[pc++];
        boolean wanted = (b & 128) != 0;
        int offset = b & 63;
        if ((b & 64) == 0) {
            offset = offset * 256 + mem[pc++];
            if (offset >= 8192) offset -= 16384;
        }
        if (outcome != wanted) return;
        if (offset == 0) leave(0);
        else if (offset == 1) leave(1);
        else pc += offset - 2;
    }

    static void leave(int value) {
        depth--;
        sp = lp;
        lp = frameLocals[depth];
        pc = framePc[depth];
        writeVar(frameStore[depth], value);
    }

    static void enter() {
        if (op[0] == 0) {
            store(0);
            return;
        }
        frameStore[depth] = mem[pc++];
        framePc[depth] = pc;
        frameLocals[depth] = lp;
        depth++;
        pc = op[0] * 2;
        int n = mem[pc++];
        lp = sp;
        for (int i = 0; i < n; i++) {
            int initial = fetch();
            stack[sp++] = i + 1 < count ? op[i + 1] : initial;
        }
    }

    static void two(int code) {
        int a = op[0];
        int b = op[1];
        switch (code) {
            case 1:
                branch(a == b || (count > 2 && a == op[2]) || (count > 3 && a == op[3]));
                break;
            case 2:
                branch(signed(a) < signed(b));
                break;
            case 3:
                branch(signed(a) > signed(b));
                break;
            case 4: {
                int v = signed(look(a)) - 1;
                put(a, v);
                branch(v < signed(b));
                break;
            }
            case 5: {
                int v = signed(look(a)) + 1;
                put(a, v);
                branch(v > signed(b));
                break;
            }
            case 6:
                branch(parent(a) == b);
                break;
            case 7:
                branch((a & b) == b);
                break;
            case 8:
                store(a | b);
                break;
            case 9:
                store(a & b);
                break;
            case 10:
                branch(a != 0 && (mem[object(a) + b / 8] & (128 >> (b % 8))) != 0);
                break;
            case 11:
                if (a != 0) mem[object(a) + b / 8] |= 128 >> (b % 8);
                break;
            case 12:
                if (a != 0) mem[object(a) + b / 8] &= 255 - (128 >> (b % 8));
                break;
            case 13:
                put(a, b);
                break;
            case 14:
                insert(a, b);
                break;
            case 15:
                store(pair((a + 2 * b) & 65535));
                break;
            case 16:
                store(mem[(a + b) & 65535]);
                break;
            case 17:
                store(property(a, b));
                break;
            case 18: {
                int p = find(a, b);
                store(p == 0 ? 0 : p + 1);
                break;
            }
            case 19:
                store(following(a, b));
                break;
            case 20:
                store(a + b);
                break;
            case 21:
                store(a - b);
                break;
            case 22:
                store(signed(a) * signed(b));
                break;
            case 23:
                store(signed(a) / signed(b));
                break;
            case 24:
                store(signed(a) % signed(b));
                break;
            default:
                unknown(code);
        }
    }

    static void one(int code) {
        int a = op[0];
        switch (code) {
            case 0:
                branch(a == 0);
                break;
            case 1: {
                int s = sibling(a);
                store(s);
                branch(s != 0);
                break;
            }
            case 2: {
                int c = child(a);
                store(c);
                branch(c != 0);
                break;
            }
            case 3:
                store(parent(a));
                break;
            case 4:
                store(a == 0 ? 0 : (mem[a - 1] >> 5) + 1);
                break;
            case 5:
                put(a, signed(look(a)) + 1);
                break;
            case 6:
                put(a, signed(look(a)) - 1);
                break;
            case 7:
                decode(a);
                break;
            case 9:
                remove(a);
                break;
            case 10:
                title(a);
                break;
            case 11:
                leave(a);
                break;
            case 12:
                pc += signed(a) - 2;
                break;
            case 13:
                decode(a * 2);
                break;
            case 14:
                store(look(a));
                break;
            case 15:
                store(a ^ 65535);
                break;
            default:
                unknown(code);
        }
    }

    static void zero(int code) {
        switch (code) {
            case 0:
                leave(1);
                break;
            case 1:
                leave(0);
                break;
            case 2:
                pc = decode(pc);
                break;
            case 3:
                pc = decode(pc);
                emit('\n');
                leave(1);
                break;
            case 4:
                break;
            case 5:
                branch(save());
                break;
            case 6:
                // A restored game goes on as if its SAVE had just succeeded.
                branch(restore());
                break;
            case 7:
                restart();
                break;
            case 8:
                leave(readVar(0));
                break;
            case 9:
                sp--;
                break;
            case 10:
                running = false;
                break;
            case 11:
                emit('\n');
                break;
            case 12:
                status();
                break;
            case 13:
                branch(sound());
                break;
            default:
                unknown(code);
        }
    }

    static void many(int code) {
        int a = op[0];
        int b = op[1];
        int c = op[2];
        switch (code) {
            case 0:
                enter();
                break;
            case 1:
                setPair((a + 2 * b) & 65535, c);
                break;
            case 2:
                mem[(a + b) & 65535] = c & 255;
                break;
            case 3:
                change(a, b, c);
                break;
            case 4:
                listen(a, b);
                break;
            case 5:
                emit((char) a);
                break;
            case 6: {
                String s = "" + signed(a);
                for (int i = 0; i < s.length(); i++) emit(s.charAt(i));
                break;
            }
            case 7: {
                int range = signed(a);
                if (range > 0) {
                    store(random(range) + 1);
                } else {
                    randomSeed(range == 0 ? (int) millis() : -range);
                    store(0);
                }
                break;
            }
            case 8:
                writeVar(0, a);
                break;
            case 9:
                put(a, readVar(0));
                break;
            case 10:
            case 11:
            case 19:
            case 20:
            case 21:
                break;
            default:
                unknown(code);
        }
    }

    static void unknown(int code) {
        emit('\n');
        println("?THE STORY USES SOMETHING UNKNOWN: " + code + " AT " + pc);
        running = false;
    }

    // --------------------------------------------------------------- objects

    static int object(int o) {
        return objects + 62 + (o - 1) * 9;
    }

    static int parent(int o) {
        return o == 0 ? 0 : mem[object(o) + 4];
    }

    static int sibling(int o) {
        return o == 0 ? 0 : mem[object(o) + 5];
    }

    static int child(int o) {
        return o == 0 ? 0 : mem[object(o) + 6];
    }

    static void remove(int o) {
        if (o == 0) return;
        int p = parent(o);
        if (p != 0) {
            if (child(p) == o) {
                mem[object(p) + 6] = sibling(o);
            } else {
                int i = child(p);
                while (i != 0 && sibling(i) != o) i = sibling(i);
                if (i != 0) mem[object(i) + 5] = sibling(o);
            }
        }
        mem[object(o) + 4] = 0;
        mem[object(o) + 5] = 0;
    }

    static void insert(int o, int into) {
        if (o == 0 || into == 0) return;
        remove(o);
        mem[object(o) + 5] = child(into);
        mem[object(o) + 4] = into;
        mem[object(into) + 6] = o;
    }

    static int first(int o) {
        int p = pair(object(o) + 7);
        return p + 1 + 2 * mem[p];
    }

    static int find(int o, int number) {
        if (o == 0) return 0;
        int p = first(o);
        while (mem[p] != 0) {
            int n = mem[p] & 31;
            if (n == number) return p;
            if (n < number) break;
            p += 2 + (mem[p] >> 5);
        }
        return 0;
    }

    static int property(int o, int number) {
        int p = find(o, number);
        if (p == 0) return pair(objects + 2 * (number - 1));
        return (mem[p] >> 5) == 0 ? mem[p + 1] : pair(p + 1);
    }

    static void change(int o, int number, int value) {
        int p = find(o, number);
        if (p == 0) return;
        if ((mem[p] >> 5) == 0) mem[p + 1] = value & 255;
        else setPair(p + 1, value);
    }

    static int following(int o, int number) {
        if (o == 0) return 0;
        int p;
        if (number == 0) {
            p = first(o);
        } else {
            p = find(o, number);
            if (p == 0) return 0;
            p += 2 + (mem[p] >> 5);
        }
        return mem[p] & 31;
    }

    static void title(int o) {
        if (o == 0) return;
        int p = pair(object(o) + 7);
        if (mem[p] != 0) decode(p + 1);
    }

    // ------------------------------------------------------------------ text

    // Writes out the packed text at an address; returns where it ends.
    static int decode(int a) {
        int shift = 0;
        int short_ = 0;
        int wide = 0;
        int high = 0;
        int w = 0;
        while ((w & 32768) == 0) {
            w = pair(a);
            a += 2;
            for (int s = 10; s >= 0; s -= 5) {
                int z = (w >> s) & 31;
                if (short_ > 0) {
                    decode(pair(abbreviations + 2 * (32 * (short_ - 1) + z)) * 2);
                    short_ = 0;
                } else if (wide == 1) {
                    high = z;
                    wide = 2;
                } else if (wide == 2) {
                    emit((char) (high * 32 + z));
                    wide = 0;
                } else if (z == 0) {
                    emit(' ');
                    shift = 0;
                } else if (z < 4) {
                    short_ = z;
                } else if (z < 6) {
                    shift = z - 3;
                } else {
                    if (shift == 2 && z == 6) wide = 1;
                    else if (shift == 2) emit(A2.charAt(z - 6));
                    else if (shift == 1) emit(UPPER.charAt(z - 6));
                    else emit(LOWER.charAt(z - 6));
                    shift = 0;
                }
            }
        }
        return a;
    }

    static void emit(char c) {
        if (caught != null) {
            caught.append(c);
        } else if (c == '\n' || c == 13) {
            flush();
            newLine();
        } else if (c == ' ') {
            flush();
            if (column < 79) {
                print(" ");
                column++;
            } else {
                newLine();
            }
        } else {
            word.append(c);
            if (word.length() >= 79) flush();
        }
    }

    static void flush() {
        int n = word.length();
        if (n == 0) return;
        if (column + n > 79) newLine();
        print(word.toString());
        column += n;
        word.setLength(0);
    }

    static void newLine() {
        println();
        column = 0;
        shown++;
        // Do not let text run past before it can be read.
        if (shown >= 27) {
            print("[MORE]");
            readKey();
            println();
            shown = 0;
        }
    }

    // The bar along the top: where you are, the score and the moves.
    static void status() {
        caught = new StringBuilder();
        title(pair(globals));
        String place = caught.toString();
        caught = null;
        fillRect(0, 0, 640, 16, 7);
        text(8, 0, place, 0, 7);
        text(440, 0, "Score: " + signed(pair(globals + 2)) + "  Moves: " + pair(globals + 4), 0, 7);
    }

    // ----------------------------------------------------------------- input

    static boolean separator(char c) {
        int n = mem[words];
        for (int i = 1; i <= n; i++) {
            if (mem[words + i] == c) return true;
        }
        return false;
    }

    static void listen(int into, int parsed) {
        status();
        flush();
        String typed = readLine().toLowerCase();
        column = 0;
        shown = 0;
        int length = typed.length();
        if (length > mem[into] - 1) length = mem[into] - 1;
        for (int i = 0; i < length; i++) {
            char c = typed.charAt(i);
            mem[into + 1 + i] = c < 127 ? c : '?';
        }
        mem[into + 1 + length] = 0;
        int most = mem[parsed];
        int found = 0;
        int i = 0;
        while (i < length && found < most) {
            char c = typed.charAt(i);
            if (c == ' ') {
                i++;
                continue;
            }
            int from = i;
            if (separator(c)) {
                i++;
            } else {
                while (i < length && typed.charAt(i) != ' ' && !separator(typed.charAt(i))) i++;
            }
            int at = parsed + 2 + 4 * found;
            setPair(at, lookUp(typed.substring(from, i)));
            mem[at + 2] = i - from;
            mem[at + 3] = from + 1;
            found++;
        }
        mem[parsed + 1] = found;
    }

    // The dictionary holds the first six letters of each word, packed.
    static int lookUp(String s) {
        int[] z = new int[12];
        int n = 0;
        for (int i = 0; i < s.length() && n < 6; i++) {
            char c = s.charAt(i);
            if (c >= 'a' && c <= 'z') {
                z[n++] = 6 + c - 'a';
            } else {
                int k = A2.indexOf("" + c);
                z[n++] = 5;
                if (k >= 2) {
                    z[n++] = 6 + k;
                } else {
                    z[n++] = 6;
                    z[n++] = c >> 5;
                    z[n++] = c & 31;
                }
            }
        }
        while (n < 6) z[n++] = 5;
        int one = z[0] * 1024 + z[1] * 32 + z[2];
        int other = z[3] * 1024 + z[4] * 32 + z[5] + 32768;
        int table = words + 1 + mem[words];
        int size = mem[table];
        int low = 0;
        int high = pair(table + 1) - 1;
        while (low <= high) {
            int middle = (low + high) / 2;
            int at = table + 3 + middle * size;
            int a = pair(at);
            int b = pair(at + 2);
            if (a == one && b == other) return at;
            if (a < one || (a == one && b < other)) low = middle + 1;
            else high = middle - 1;
        }
        return 0;
    }

    // ----------------------------------------------------------------- games

    static boolean save() {
        StringBuilder s = new StringBuilder();
        s.append(pc).append(',').append(sp).append(',').append(lp).append(',').append(depth);
        for (int i = 0; i < changeable; i++) s.append(',').append(mem[i] ^ start[i]);
        for (int i = 0; i < sp; i++) s.append(',').append(stack[i]);
        for (int i = 0; i < depth; i++) {
            s.append(',').append(framePc[i]).append(',').append(frameLocals[i]).append(',').append(frameStore[i]);
        }
        writeFile(SAVED, s.toString());
        return true;
    }

    static boolean restore() {
        if (!fileExists(SAVED)) return false;
        String[] s = readFile(SAVED).split(",");
        if (s.length < 4 + changeable) return false;
        int n = 0;
        pc = Integer.parseInt(s[n++]);
        sp = Integer.parseInt(s[n++]);
        lp = Integer.parseInt(s[n++]);
        depth = Integer.parseInt(s[n++]);
        for (int i = 0; i < changeable; i++) mem[i] = start[i] ^ Integer.parseInt(s[n++]);
        for (int i = 0; i < sp; i++) stack[i] = Integer.parseInt(s[n++]);
        for (int i = 0; i < depth; i++) {
            framePc[i] = Integer.parseInt(s[n++]);
            frameLocals[i] = Integer.parseInt(s[n++]);
            frameStore[i] = Integer.parseInt(s[n++]);
        }
        return true;
    }

    static void restart() {
        System.arraycopy(start, 0, mem, 0, changeable);
        sp = 0;
        lp = 0;
        depth = 0;
        pc = pair(6);
    }

    // Is the story as it was made?
    static boolean sound() {
        int end = pair(26) * 2;
        int sum = 0;
        for (int i = 64; i < end; i++) sum += i < changeable ? start[i] : mem[i];
        return (sum & 65535) == pair(28);
    }
}

/*STORY*/

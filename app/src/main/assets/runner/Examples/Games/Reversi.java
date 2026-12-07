// Reversi against the datapad. You are the white discs: touch a square.
// The new disc drops in and bounces, and the ones it takes leap up one after
// another, spinning over to their new colour.
import javax.microedition.midlet.MIDlet;
import javax.microedition.lcdui.*;

public class Reversi extends MIDlet {
    public void startApp() {
        Display.getDisplay(this).setCurrent(new Table());
    }
}

class Table extends Canvas {
    static final int EMPTY = 0, YOU = 1, PAD = 2;
    static final int SIZE = 56, LEFT_EDGE = 20, TOP_EDGE = 16;

    static final int DROP_MS = 420, HOP_MS = 520, STEP_MS = 90, LAND_MS = 160;

    int[] board = new int[64];

    // The move being played out: when each square starts to move, and its old colour.
    int[] starts = new int[64];
    int[] was = new int[64];
    boolean[] moving = new boolean[64];
    boolean[] landed = new boolean[64];
    int placed = -1;
    int clock = 0;
    int page = 0;
    int turn = YOU;
    String note = "YOUR MOVE";

    Table() { start(); }

    void start() {
        for (int i = 0; i < 64; i++) board[i] = EMPTY;
        board[27] = YOU;
        board[36] = YOU;
        board[28] = PAD;
        board[35] = PAD;
        turn = YOU;
        note = "YOUR MOVE";
    }

    /** How many discs a move at x, y would turn; turns them when asked. */
    int flips(int x, int y, int who, boolean turnThem) {
        if (board[y * 8 + x] != EMPTY) return 0;
        int other = 3 - who;
        int total = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dy == 0) continue;
                int n = 0;
                int cx = x + dx, cy = y + dy;
                while (cx >= 0 && cy >= 0 && cx < 8 && cy < 8 && board[cy * 8 + cx] == other) {
                    cx += dx;
                    cy += dy;
                    n++;
                }
                if (n == 0 || cx < 0 || cy < 0 || cx > 7 || cy > 7 || board[cy * 8 + cx] != who) continue;
                total += n;
                if (turnThem) {
                    for (int i = 1; i <= n; i++) {
                        int at = (y + dy * i) * 8 + x + dx * i;
                        board[at] = who;
                        // The farther from the new disc, the later it jumps.
                        moving[at] = true;
                        was[at] = other;
                        starts[at] = DROP_MS * 6 / 10 + (i - 1) * STEP_MS;
                    }
                }
            }
        }
        if (turnThem && total > 0) {
            board[y * 8 + x] = who;
            placed = y * 8 + x;
            moving[placed] = true;
            was[placed] = EMPTY;
            starts[placed] = 0;
        }
        return total;
    }

    boolean canMove(int who) {
        for (int i = 0; i < 64; i++) {
            if (flips(i % 8, i / 8, who, false) > 0) return true;
        }
        return false;
    }

    /** Corners are gold, the squares beside them are traps. */
    int worth(int x, int y) {
        boolean ex = x == 0 || x == 7;
        boolean ey = y == 0 || y == 7;
        boolean nx = x == 1 || x == 6;
        boolean ny = y == 1 || y == 6;
        if (ex && ey) return 100;
        if ((nx || ex) && (ny || ey) && (nx || ny)) return -30;
        if (ex || ey) return 8;
        return 0;
    }

    void reply() {
        int best = -1000, at = -1;
        for (int i = 0; i < 64; i++) {
            int n = flips(i % 8, i / 8, PAD, false);
            if (n == 0) continue;
            int score = n + worth(i % 8, i / 8);
            if (score > best) {
                best = score;
                at = i;
            }
        }
        if (at >= 0) {
            flips(at % 8, at / 8, PAD, true);
            animate();
        }
    }

    /** Plays the last move out. Everything goes by the clock, not by frames. */
    void animate() {
        int end = 0;
        for (int i = 0; i < 64; i++) {
            landed[i] = false;
            int length = i == placed ? DROP_MS : HOP_MS;
            if (moving[i] && starts[i] + length + LAND_MS > end) end = starts[i] + length + LAND_MS;
        }
        long from = System.currentTimeMillis();
        int heard = 0;
        clock = 0;
        while (clock < end) {
            for (int i = 0; i < 64; i++) {
                if (!moving[i] || landed[i]) continue;
                // The new disc is first heard when it hits, not when it stops bouncing.
                int down = starts[i] + (i == placed ? DROP_MS * 6 / 10 : HOP_MS);
                if (clock >= down) {
                    landed[i] = true;
                    tone(0, i == placed ? 160 : 440 + 70 * heard++, 40);
                }
            }
            repaint();
            Thread.sleep(15);
            clock = (int) (System.currentTimeMillis() - from);
        }
        for (int i = 0; i < 64; i++) moving[i] = false;
        placed = -1;
        repaint();
    }

    /** A disc seen at an angle: its middle, its width and height, and its thickness. */
    void disc(Graphics g, int cx, int cy, int w, int h, int who) {
        g.setPaletteColor(who == YOU ? 24 : 16);
        g.fillArc(cx - w / 2, cy - h / 2 + 4, w, h, 0, 360);
        g.setPaletteColor(who == YOU ? 15 : 18);
        g.fillArc(cx - w / 2, cy - h / 2, w, h, 0, 360);
        g.setPaletteColor(who == YOU ? 7 : 22);
        g.drawArc(cx - w / 2, cy - h / 2, w, h, 0, 360);
        if (h > 20) g.drawArc(cx - w / 2 + 6, cy - h / 2 + 5, w - 12, h - 12, 100, 60);
    }

    void shadow(Graphics g, int cx, int cy, int height) {
        int w = 40 - height / 5;
        if (w < 12) w = 12;
        g.setColor(0, 55, 20);
        g.fillArc(cx - w / 2, cy + 12 - w / 6, w, w / 3, 0, 360);
    }

    /** A disc that is on its way down, in the air or settling. */
    void jumper(Graphics g, int i) {
        int cx = LEFT_EDGE + (i % 8) * SIZE + SIZE / 2;
        int cy = TOP_EDGE + (i / 8) * SIZE + SIZE / 2;
        int t = clock - starts[i];
        int wide = SIZE - 12;
        if (i == placed) {
            if (t >= DROP_MS) {
                disc(g, cx, cy, wide, wide, board[i]);
                return;
            }
            double p = (double) t / DROP_MS;
            double height;
            if (p < 0.6) {
                double q = p / 0.6;
                height = 190 * (1 - q * q);
            } else {
                double q = (p - 0.6) / 0.4;
                height = 30 * 4 * q * (1 - q);
            }
            // Squashed for a moment where it hits.
            int squash = Math.abs(p - 0.6) < 0.07 ? 10 : 0;
            shadow(g, cx, cy, (int) height);
            disc(g, cx, cy - (int) height + squash / 2, wide + squash, wide - squash, board[i]);
            return;
        }
        if (t < 0) {
            disc(g, cx, cy, wide, wide, was[i]);
            return;
        }
        if (t >= HOP_MS) {
            int after = t - HOP_MS;
            int squash = 0;
            if (after < LAND_MS) {
                squash = 12 * (LAND_MS - after) / LAND_MS;
                // A ring thrown out by the landing.
                int r = SIZE / 2 + after / 8;
                g.setPaletteColor(board[i] == YOU ? 14 : 11);
                g.drawArc(cx - r, cy - r / 2 + 10, 2 * r, r, 0, 360);
            }
            disc(g, cx, cy + squash / 2, wide + squash, wide - squash, board[i]);
            return;
        }
        double p = (double) t / HOP_MS;
        int height = (int) (90 * 4 * p * (1 - p));
        // One and a half turns, so that it comes down on its other face.
        double angle = p * 3 * Math.PI;
        int h = (int) (wide * Math.abs(Math.cos(angle)));
        if (h < 6) h = 6;
        int face = ((int) (angle / Math.PI + 0.5)) % 2 == 0 ? was[i] : board[i];
        int grow = height / 8;
        shadow(g, cx, cy, height);
        disc(g, cx, cy - height, wide + grow, h + grow * h / wide, face);
    }

    int count(int who) {
        int n = 0;
        for (int v : board) if (v == who) n++;
        return n;
    }

    protected void pointerPressed(int px, int py) {
        if (turn == 0) {
            start();
            repaint();
            return;
        }
        if (px < LEFT_EDGE || py < TOP_EDGE) return;
        int x = (px - LEFT_EDGE) / SIZE;
        int y = (py - TOP_EDGE) / SIZE;
        if (x > 7 || y > 7 || flips(x, y, YOU, true) == 0) {
            tone(110, 80);
            return;
        }
        note = "THINKING";
        animate();
        do {
            Thread.sleep(400);
            reply();
            repaint();
        } while (!canMove(YOU) && canMove(PAD));
        if (canMove(YOU)) {
            note = "YOUR MOVE";
        } else {
            turn = 0;
            int a = count(YOU), b = count(PAD);
            note = a > b ? "YOU WIN" : a < b ? "I WIN" : "A DRAW";
        }
        repaint();
    }

    protected void paint(Graphics g) {
        // Drawn on the hidden page and then shown, so nothing flickers.
        page = 1 - page;
        drawPage(page);
        g.setColor(0, 0, 0);
        g.fillRect(0, 0, 640, 480);
        g.setColor(0, 110, 40);
        g.fillRect(LEFT_EDGE, TOP_EDGE, 8 * SIZE, 8 * SIZE);
        g.setColor(0, 0, 0);
        for (int i = 0; i <= 8; i++) {
            g.drawLine(LEFT_EDGE + i * SIZE, TOP_EDGE, LEFT_EDGE + i * SIZE, TOP_EDGE + 8 * SIZE);
            g.drawLine(LEFT_EDGE, TOP_EDGE + i * SIZE, LEFT_EDGE + 8 * SIZE, TOP_EDGE + i * SIZE);
        }
        for (int i = 0; i < 64; i++) {
            int x = LEFT_EDGE + (i % 8) * SIZE;
            int y = TOP_EDGE + (i / 8) * SIZE;
            if (moving[i]) continue;
            if (board[i] != EMPTY) {
                disc(g, x + SIZE / 2, y + SIZE / 2, SIZE - 12, SIZE - 12, board[i]);
            } else if (placed < 0 && turn == YOU && flips(i % 8, i / 8, YOU, false) > 0) {
                g.setColor(120, 200, 120);
                g.fillArc(x + SIZE / 2 - 3, y + SIZE / 2 - 3, 7, 7, 0, 360);
            }
        }
        // Those in motion last, so that they pass over their neighbours.
        for (int i = 0; i < 64; i++) {
            if (moving[i]) jumper(g, i);
        }
        g.setColor(255, 255, 255);
        g.drawString("YOU (WHITE): " + count(YOU), 490, 60, Graphics.TOP | Graphics.LEFT);
        g.drawString("DATAPAD:     " + count(PAD), 490, 90, Graphics.TOP | Graphics.LEFT);
        g.setColor(255, 220, 0);
        g.drawString(note, 490, 150, Graphics.TOP | Graphics.LEFT);
        if (turn == 0) g.drawString("TOUCH TO PLAY", 490, 180, Graphics.TOP | Graphics.LEFT);
        showPage(page);
    }
}

// Pipes that wander and turn until the screen is full, then again.
import java.util.Random;

public class Pipes {
    static final int CELL = 32;
    static final int W = 640 / CELL;
    static final int H = 480 / CELL;
    static Random random = new Random();
    static int[] dx = {1, 0, -1, 0};
    static int[] dy = {0, 1, 0, -1};

    public static void main(String[] args) {
        while (true) {
            cls(0);
            for (int i = 0; i < 12; i++) pipe(i);
            Thread.sleep(1500);
        }
    }

    static void pipe(int n) {
        // Three shades of one hue: shadow, body and shine.
        int hue = random.nextInt(24);
        int dark = 104 + hue;
        int body = 32 + hue;
        int shine = 56 + hue;
        int x = random.nextInt(W);
        int y = random.nextInt(H);
        int way = random.nextInt(4);
        joint(x, y, dark, body, shine);
        int length = 20 + random.nextInt(30);
        for (int step = 0; step < length; step++) {
            int turn = way;
            if (random.nextInt(4) == 0) turn = (way + 1 + 2 * random.nextInt(2)) % 4;
            int nx = x + dx[turn];
            int ny = y + dy[turn];
            if (nx < 0 || ny < 0 || nx >= W || ny >= H) {
                way = (way + 1) % 4;
                continue;
            }
            if (turn != way) joint(x, y, dark, body, shine);
            way = turn;
            tube(x, y, nx, ny, dark, body, shine);
            x = nx;
            y = ny;
            Thread.sleep(12);
        }
        joint(x, y, dark, body, shine);
    }

    static void tube(int x0, int y0, int x1, int y1, int dark, int body, int shine) {
        int ax = Math.min(x0, x1) * CELL + CELL / 2;
        int ay = Math.min(y0, y1) * CELL + CELL / 2;
        if (y0 == y1) {
            fillRect(ax, ay - 8, CELL, 16, dark);
            fillRect(ax, ay - 6, CELL, 10, body);
            fillRect(ax, ay - 4, CELL, 3, shine);
        } else {
            fillRect(ax - 8, ay, 16, CELL, dark);
            fillRect(ax - 6, ay, 10, CELL, body);
            fillRect(ax - 4, ay, 3, CELL, shine);
        }
    }

    static void joint(int x, int y, int dark, int body, int shine) {
        int cx = x * CELL + CELL / 2;
        int cy = y * CELL + CELL / 2;
        fillCircle(cx, cy, 11, dark);
        fillCircle(cx - 1, cy - 1, 9, body);
        fillCircle(cx - 3, cy - 3, 3, shine);
    }
}

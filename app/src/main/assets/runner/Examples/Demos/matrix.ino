// Falling code. 80 columns of half-width katakana and digits.
// Touch to make it rain harder under your finger.
#define COLS 80
#define ROWS 30
#define TRAIL 14

int head[COLS];
int speed[COLS];
int tick = 0;

char glyph() {
  if (random(4) == 0) return (char)('0' + random(10));
  return (char)(0xFF66 + random(56));
}

void draw(int col, int row, int colour) {
  if (row >= 0 && row < ROWS) text(col * 8, row * 16, glyph(), colour, 0);
}

void blank(int col, int row) {
  if (row >= 0 && row < ROWS) fillRect(col * 8, row * 16, 8, 16, 0);
}

void setup() {
  palette(200, 220, 255, 220);
  palette(201, 60, 255, 90);
  palette(202, 0, 170, 50);
  palette(203, 0, 90, 25);
  for (int i = 0; i < COLS; i++) {
    head[i] = -random(60);
    speed[i] = 1 + random(3);
  }
}

void loop() {
  tick++;
  for (int c = 0; c < COLS; c++) {
    if (tick % speed[c] != 0) continue;
    int h = head[c];
    draw(c, h, 200);
    draw(c, h - 1, 201);
    draw(c, h - 5, 202);
    draw(c, h - 9, 203);
    blank(c, h - TRAIL);
    head[c] = h + 1;
    if (h - TRAIL > ROWS) {
      head[c] = -random(30);
      speed[c] = 1 + random(3);
    }
  }
  if (touched()) {
    int c = constrain(touchX() / 8 + random(-3, 4), 0, COLS - 1);
    head[c] = touchY() / 16;
    speed[c] = 1;
  }
  delay(30);
}

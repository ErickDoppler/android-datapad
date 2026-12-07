// Fire: heat rises, spreads and cools. Touch to light a new spot.
#define W 80
#define H 42

byte heat[W * (H + 2)];
byte shown[W * H];

void setup() {
  // 64 colours from black through red and yellow to white.
  for (int i = 0; i < 64; i++) {
    palette(64 + i, min(255, i * 12), constrain((i - 18) * 8, 0, 255), constrain((i - 46) * 14, 0, 255));
  }
}

void loop() {
  for (int x = 0; x < W; x++) {
    int v = random(100) < 45 ? 63 + random(40) : random(20);
    heat[W * H + x] = v;
    heat[W * (H + 1) + x] = v;
  }
  if (touched()) {
    int tx = constrain(touchX() / 8, 2, W - 3);
    int ty = constrain((touchY() - 144) / 8, 1, H - 3);
    for (int d = -2; d <= 2; d++) heat[ty * W + tx + d] = 120;
  }
  for (int y = 0; y < H; y++) {
    int row = y * W;
    for (int x = 0; x < W; x++) {
      int below = row + W + x;
      int left = x > 0 ? heat[below - 1] : heat[below];
      int right = x < W - 1 ? heat[below + 1] : heat[below];
      int v = (left + heat[below] + right + heat[below + W]) * 32 / 130;
      heat[row + x] = v;
      int c = min(v, 63);
      if (shown[row + x] != c) {
        shown[row + x] = c;
        fillRect(x * 8, 144 + y * 8, 8, 8, 64 + c);
      }
    }
  }
}

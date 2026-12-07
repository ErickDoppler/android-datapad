// Walking a maze, seen from inside. It walks by itself; use the arrow
// keys (or touch left, right, top, bottom) to take over.
#define N 15
#define COLS 160
#define VIEW 400

byte wall[N * N];
float px = 1.5, py = 1.5, angle = 0;
int dir = 0;
bool manual = false;
int page = 0;
const int DX[4] = {1, 0, -1, 0};
const int DY[4] = {0, 1, 0, -1};

bool solid(int x, int y) {
  return x < 0 || y < 0 || x >= N || y >= N || wall[y * N + x] != 0;
}

// A maze with one way between any two places: carve from cell to cell.
void build() {
  for (int i = 0; i < N * N; i++) wall[i] = 1;
  int stack[N * N];
  int top = 0;
  stack[0] = N + 1;
  wall[N + 1] = 0;
  while (top >= 0) {
    int at = stack[top];
    int x = at % N;
    int y = at / N;
    int open[4];
    int n = 0;
    for (int d = 0; d < 4; d++) {
      int tx = x + 2 * DX[d];
      int ty = y + 2 * DY[d];
      if (tx > 0 && ty > 0 && tx < N - 1 && ty < N - 1 && wall[ty * N + tx] == 1) open[n++] = d;
    }
    if (n == 0) {
      top--;
      continue;
    }
    int d = open[random(n)];
    wall[(y + DY[d]) * N + x + DX[d]] = 0;
    wall[(y + 2 * DY[d]) * N + x + 2 * DX[d]] = 0;
    stack[++top] = (y + 2 * DY[d]) * N + x + 2 * DX[d];
  }
}

void look() {
  drawPage(page);
  fillRect(0, 0, 640, VIEW / 2, 17);
  fillRect(0, VIEW / 2, 640, VIEW / 2, 20);
  fillRect(0, VIEW, 640, 480 - VIEW, 0);
  for (int c = 0; c < COLS; c++) {
    float ray = angle + atan((c - COLS / 2) / 138.0);
    float rx = cos(ray);
    float ry = sin(ray);
    float d = 0.05;
    int side = 0;
    while (d < 16) {
      int mx = (int)(px + rx * d);
      int my = (int)(py + ry * d);
      if (solid(mx, my)) {
        float fx = px + rx * d - mx;
        side = (fx < 0.07 || fx > 0.93) ? 1 : 0;
        break;
      }
      d += 0.04;
    }
    float flat = d * cos(ray - angle);
    int h = min(VIEW, (int)(420 / flat));
    int shade = constrain(7 - (int)d, 0, 7);
    fillRect(c * 4, (VIEW - h) / 2, 4, h, side == 1 ? 224 + shade : 232 + shade);
  }
  // The map in the corner.
  for (int y = 0; y < N; y++)
    for (int x = 0; x < N; x++) fillRect(560 + x * 5, 405 + y * 5, 5, 5, wall[y * N + x] ? DARKGRAY : BLACK);
  fillRect(560 + (int)px * 5, 405 + (int)py * 5, 5, 5, YELLOW);
  text(8, 420, manual ? "YOU ARE WALKING" : "AUTOMATIC - TOUCH OR ARROWS TO TAKE OVER", LIGHTGRAY);
  showPage(page);
  page = 1 - page;
}

int command() {
  int k = key();
  if (k == KEY_UP) return 1;
  if (k == KEY_LEFT) return 2;
  if (k == KEY_RIGHT) return 3;
  if (k == KEY_DOWN) return 4;
  if (touched()) {
    int x = touchX();
    int y = touchY();
    if (x < 200) return 2;
    if (x > 440) return 3;
    return y < 280 ? 1 : 4;
  }
  return 0;
}

void turn(int by) {
  float from = angle;
  dir = (dir + by + 4) % 4;
  for (int i = 1; i <= 6; i++) {
    angle = from + by * HALF_PI * i / 6;
    look();
  }
  angle = dir * HALF_PI;
}

void walk(int sign) {
  int tx = (int)px + sign * DX[dir];
  int ty = (int)py + sign * DY[dir];
  if (solid(tx, ty)) {
    tone(80, 60);
    return;
  }
  for (int i = 0; i < 5; i++) {
    px += sign * DX[dir] / 5.0;
    py += sign * DY[dir] / 5.0;
    look();
  }
  px = tx + 0.5;
  py = ty + 0.5;
}

void setup() {
  build();
  // Wall colours, darker with distance; side walls a little blue.
  for (int i = 0; i < 8; i++) {
    palette(224 + i, 10 + i * 14, 30 + i * 22, 50 + i * 28);
    palette(232 + i, 10 + i * 18, 30 + i * 28, 30 + i * 22);
  }
  if (solid(2, 1)) {
    dir = 1;
    angle = HALF_PI;
  }
  look();
}

void loop() {
  int c = command();
  if (c != 0) manual = true;
  if (manual) {
    if (c == 1) walk(1);
    else if (c == 4) walk(-1);
    else if (c == 2) turn(-1);
    else if (c == 3) turn(1);
    else delay(30);
    return;
  }
  // Hand on the right wall.
  int right = (dir + 1) % 4;
  if (!solid((int)px + DX[right], (int)py + DY[right])) {
    turn(1);
    walk(1);
  } else if (!solid((int)px + DX[dir], (int)py + DY[dir])) {
    walk(1);
  } else {
    turn(-1);
  }
}

// Artificial horizon. Hold the datapad upright before you like a cockpit
// instrument; bank and pitch it. Touch to set the present attitude as level.
#define CX 320
#define CY 240
#define R 220

float roll = 0, pitch = 0, zeroRoll = 0, zeroPitch = 0;
int page = 0;

void setup() {
  palette(208, 40, 120, 220);
  palette(209, 130, 80, 30);
}

void ladder(float s, float c) {
  for (int deg = -30; deg <= 30; deg += 10) {
    if (deg == 0) continue;
    float off = (pitch - deg) * 5;
    if (abs(off) > 150) continue;
    int half = deg % 20 == 0 ? 60 : 35;
    float mx = CX + off * s;
    float my = CY + off * c;
    line(mx - half * c, my + half * s, mx + half * c, my - half * s, WHITE);
    text(mx + (half + 6) * c - 8, my - (half + 6) * s - 8, abs(deg), WHITE);
  }
}

void loop() {
  roll += (sensor("roll") - zeroRoll - roll) * 0.4;
  pitch += (sensor("pitch") - zeroPitch - pitch) * 0.4;
  if (touched()) {
    zeroRoll = sensor("roll");
    zeroPitch = sensor("pitch");
  }
  float s = sin(radians(roll));
  float c = cos(radians(roll));
  drawPage(page);
  cls(0);
  // Sky and ground, a strip at a time.
  float slope = abs(c) < 0.05 ? 20 : s / c;
  float drop = constrain(pitch * 5 / (abs(c) < 0.3 ? 0.3 : abs(c)), -400, 400);
  for (int x = CX - R; x < CX + R; x += 4) {
    float dx = x + 2 - CX;
    int h = (int)sqrt(R * R - dx * dx);
    int edge = (int)constrain(CY + drop - dx * slope, CY - h, CY + h);
    int above = abs(roll) > 90 ? 209 : 208;
    int below = abs(roll) > 90 ? 208 : 209;
    fillRect(x, CY - h, 4, edge - (CY - h), above);
    fillRect(x, edge, 4, CY + h - edge, below);
  }
  ladder(s, c);
  circle(CX, CY, R, WHITE);
  // The roll scale and its pointer.
  for (int a = -60; a <= 60; a += 15) {
    float t = radians(a);
    line(CX + R * sin(t), CY - R * cos(t), CX + (R + (a % 30 == 0 ? 16 : 9)) * sin(t), CY - (R + (a % 30 == 0 ? 16 : 9)) * cos(t), WHITE);
  }
  float p = radians(-roll);
  fillCircle(CX + (R - 14) * sin(p), CY - (R - 14) * cos(p), 7, YELLOW);
  // The little aeroplane stays put.
  fillRect(CX - 110, CY - 3, 70, 6, YELLOW);
  fillRect(CX + 40, CY - 3, 70, 6, YELLOW);
  fillRect(CX - 4, CY - 4, 8, 8, YELLOW);
  text(8, 8, "ROLL  " + String(roll, 0), WHITE);
  text(8, 28, "PITCH " + String(pitch, 0), WHITE);
  showPage(page);
  page = 1 - page;
  delay(20);
}

// Everything the datapad can feel, as numbers and bars.
const int N = 12;
String names[N] = {"ax", "ay", "az", "gx", "gy", "gz", "mx", "my", "mz", "light", "pressure", "battery"};
String units[N] = {"m/s2", "m/s2", "m/s2", "rad/s", "rad/s", "rad/s", "uT", "uT", "uT", "lux", "hPa", "%"};
float full[N] = {12, 12, 12, 6, 6, 6, 80, 80, 80, 2000, 1100, 100};

void setup() {
  cls(0);
  text(8, 8, "SENSORS (a sensor this datapad lacks reads 0)", YELLOW);
}

void loop() {
  for (int i = 0; i < N; i++) {
    int y = 48 + i * 34;
    float v = sensor(names[i]);
    text(8, y, names[i] + "        ", WHITE, 0);
    text(90, y, String(v, 2) + " " + units[i] + "      ", LIGHTGRAY, 0);
    int w = (int)constrain(v / full[i] * 150, -150, 150);
    fillRect(300, y, 320, 16, 18);
    if (w >= 0) fillRect(460, y + 2, w, 12, LIGHTGREEN);
    else fillRect(460 + w, y + 2, -w, 12, LIGHTRED);
    fillRect(459, y, 2, 16, WHITE);
  }
  delay(100);
}

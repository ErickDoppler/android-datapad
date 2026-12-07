// Arduino C style: setup() once, then loop() for ever.
// There are no pins here, so the screen is the lamp.

bool lit = false;
int count = 0;

void setup() {
  Serial.begin(9600);
  Serial.println("BLINK");
}

void loop() {
  lit = !lit;
  fillCircle(320, 240, 80, lit ? YELLOW : DARKGRAY);
  if (lit) {
    count++;
    locate(2, 0);
    Serial.print("FLASHES: ");
    Serial.println(count);
    tone(660, 40);
  }
  delay(500);
}

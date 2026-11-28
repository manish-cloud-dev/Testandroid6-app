#include <SoftwareSerial.h>

// HC-05 Connections:
// HC-05 TX -> Arduino Pin 10
// HC-05 RX -> Arduino Pin 11 (Use a 1k/2k voltage divider to drop 5V to 3.3V)
SoftwareSerial BTSerial(10, 11);

// L298N Motor Driver Pins (Use PWM pins for speed control)
const int ENA = 5;  // Left Motor Speed (PWM)
const int IN1 = 2;  // Left Motor Dir 1
const int IN2 = 3;  // Left Motor Dir 2

const int ENB = 6;  // Right Motor Speed (PWM)
const int IN3 = 4;  // Right Motor Dir 1
const int IN4 = 7;  // Right Motor Dir 2

String inputBuffer = "";
unsigned long lastPacketTime = 0;
const unsigned long FAILSAFE_TIMEOUT = 500; // Stop if no data for 500ms

void setup() {
  Serial.begin(9600);
  BTSerial.begin(9600); // Default HC-05 data baud rate

  pinMode(ENA, OUTPUT);
  pinMode(IN1, OUTPUT);
  pinMode(IN2, OUTPUT);
  pinMode(ENB, OUTPUT);
  pinMode(IN3, OUTPUT);
  pinMode(IN4, OUTPUT);

  stopMotors();
  Serial.println("HC-05 Dual-Stick RC Receiver Ready");
}

void loop() {
  // Read incoming packets formatted as <throttle,steering>\n
  while (BTSerial.available() > 0) {
    char c = BTSerial.read();
    if (c == '<') {
      inputBuffer = "";
    } else if (c == '>') {
      parseAndDrive(inputBuffer);
      lastPacketTime = millis();
    } else {
      inputBuffer += c;
    }
  }

  // Safety Failsafe: stop motors if connection drops
  if (millis() - lastPacketTime > FAILSAFE_TIMEOUT) {
    stopMotors();
  }
}

void parseAndDrive(String data) {
  int commaIndex = data.indexOf(',');
  if (commaIndex == -1) return;

  int throttle = data.substring(0, commaIndex).toInt(); // -255 to +255
  int steering = data.substring(commaIndex + 1).toInt(); // -255 to +255

  // Arcade drive mixing for 2-wheel differential robot
  int leftSpeed  = constrain(throttle + steering, -255, 255);
  int rightSpeed = constrain(throttle - steering, -255, 255);

  setMotor(ENA, IN1, IN2, leftSpeed);
  setMotor(ENB, IN3, IN4, rightSpeed);
}

void setMotor(int enPin, int dir1, int dir2, int speed) {
  if (speed > 15) { // Forward (deadzone of 15)
    digitalWrite(dir1, HIGH);
    digitalWrite(dir2, LOW);
    analogWrite(enPin, speed);
  } else if (speed < -15) { // Reverse
    digitalWrite(dir1, LOW);
    digitalWrite(dir2, HIGH);
    analogWrite(enPin, abs(speed));
  } else { // Stop
    digitalWrite(dir1, LOW);
    digitalWrite(dir2, LOW);
    analogWrite(enPin, 0);
  }
}

void stopMotors() {
  setMotor(ENA, IN1, IN2, 0);
  setMotor(ENB, IN3, IN4, 0);
}

#include <SoftwareSerial.h>

// HC-05 Connections:
// HC-05 TX -> Arduino Pin 10
// HC-05 RX -> Arduino Pin 11 (Use 1k/2k voltage divider)
SoftwareSerial BTSerial(10, 11);

// L298N Motor Driver Pins
const uint8_t ENA = 5;  // Left Motor Speed (PWM)
const uint8_t IN1 = 2;  // Left Motor Dir 1
const uint8_t IN2 = 3;  // Left Motor Dir 2

const uint8_t ENB = 6;  // Right Motor Speed (PWM)
const uint8_t IN3 = 4;  // Right Motor Dir 1
const uint8_t IN4 = 7;  // Right Motor Dir 2

// --- MOTOR CALIBRATION SETTINGS ---
const uint8_t DEADZONE = 15;

// Minimum PWM to overcome friction (always positive values)
const uint8_t LEFT_MIN_FWD  = 100;
const uint8_t LEFT_MIN_REV  = 120;
const uint8_t RIGHT_MIN_FWD = 90;
const uint8_t RIGHT_MIN_REV = 98;

// Maximum PWM limits (adjust down from 255 to cap top speed or balance drift)
const uint8_t LEFT_MAX_PWM  = 255;
const uint8_t RIGHT_MAX_PWM = 255;
// ----------------------------------

// Fixed buffer for fast, fragment-free serial parsing
const uint8_t MAX_BUFFER = 16;
char inputBuffer[MAX_BUFFER];
uint8_t bufferIndex = 0;
bool receiving = false;

unsigned long lastPacketTime = 0;
const unsigned long FAILSAFE_TIMEOUT = 500;
bool isStopped = true;

void setup() {
  Serial.begin(9600);
  BTSerial.begin(9600);

  pinMode(ENA, OUTPUT);
  pinMode(IN1, OUTPUT);
  pinMode(IN2, OUTPUT);
  pinMode(ENB, OUTPUT);
  pinMode(IN3, OUTPUT);
  pinMode(IN4, OUTPUT);

  stopMotors();
  lastPacketTime = millis();
  Serial.println(F("HC-05 Dual-Stick RC Receiver Ready"));
}

void loop() {
  while (BTSerial.available() > 0) {
    char c = BTSerial.read();

    if (c == '<') {
      receiving = true;
      bufferIndex = 0;
    } else if (c == '>' && receiving) {
      inputBuffer[bufferIndex] = '\0';
      parseAndDrive(inputBuffer);
      lastPacketTime = millis();
      isStopped = false;
      receiving = false;
    } else if (receiving) {
      if (bufferIndex < MAX_BUFFER - 1) {
        inputBuffer[bufferIndex++] = c;
      } else {
        receiving = false; // Discard corrupted/oversized packet
        bufferIndex = 0;
      }
    }
  }

  // Safety Failsafe: stop motors once if connection drops
  if (!isStopped && (millis() - lastPacketTime > FAILSAFE_TIMEOUT)) {
    stopMotors();
    isStopped = true;
  }
}

void parseAndDrive(char* data) {
  char* commaPtr = strchr(data, ',');
  if (commaPtr == NULL) return;

  *commaPtr = '\0';
  int throttle = constrain(atoi(data), -255, 255);
  int steering = constrain(atoi(commaPtr + 1), -255, 255);

  // Arcade drive mixing
  int leftSpeed  = constrain(throttle + steering, -255, 255);
  int rightSpeed = constrain(throttle - steering, -255, 255);

  setMotor(ENA, IN1, IN2, leftSpeed, LEFT_MIN_FWD, LEFT_MIN_REV, LEFT_MAX_PWM);
  setMotor(ENB, IN3, IN4, rightSpeed, RIGHT_MIN_FWD, RIGHT_MIN_REV, RIGHT_MAX_PWM);
}

void setMotor(uint8_t enPin, uint8_t dir1, uint8_t dir2, int speed, uint8_t minFwd, uint8_t minRev, uint8_t maxPwm) {
  if (speed > DEADZONE) {
    uint8_t pwm = map(speed, DEADZONE + 1, 255, minFwd, maxPwm);
    digitalWrite(dir1, HIGH);
    digitalWrite(dir2, LOW);
    analogWrite(enPin, pwm);
  } else if (speed < -DEADZONE) {
    uint8_t pwm = map(-speed, DEADZONE + 1, 255, minRev, maxPwm);
    digitalWrite(dir1, LOW);
    digitalWrite(dir2, HIGH);
    analogWrite(enPin, pwm);
  } else {
    digitalWrite(dir1, LOW);
    digitalWrite(dir2, LOW);
    analogWrite(enPin, 0);
  }
}

void stopMotors() {
  setMotor(ENA, IN1, IN2, 0, 0, 0, 0);
  setMotor(ENB, IN3, IN4, 0, 0, 0, 0);
}

#include <SoftwareSerial.h>
#include <Wire.h>
#include <Servo.h>
#include <string.h>
#include <stdlib.h>

// HC-05: TX -> Arduino pin 10; RX <- Arduino pin 11 via voltage divider
SoftwareSerial BTSerial(10, 11);

// L298N motor driver pins
const uint8_t ENA = 5;
const uint8_t IN1 = 2;
const uint8_t IN2 = 3;

const uint8_t ENB = 6;
const uint8_t IN3 = 4;
const uint8_t IN4 = 7;

// Added outputs
const uint8_t SERVO_PIN = 8;
const uint8_t HORN_PIN = 9;
const uint8_t LED_PIN = 12;

// Future buttons are parsed but have no assigned hardware action yet.
bool futureButton3 = false;
bool futureButton4 = false;

// Servo limits; adjust for your camera mount to avoid binding.
const int SERVO_LEFT_DEG = 20;
const int SERVO_CENTER_DEG = 90;
const int SERVO_RIGHT_DEG = 160;

Servo cameraServo;
int cameraPan = 0;

const uint8_t DEADZONE = 15;
const uint8_t LEFT_MIN_FWD = 100;
const uint8_t LEFT_MIN_REV = 120;
const uint8_t RIGHT_MIN_FWD = 90;
const uint8_t RIGHT_MIN_REV = 98;
const uint8_t LEFT_MAX_PWM = 255;
const uint8_t RIGHT_MAX_PWM = 255;

const float MAX_TURN_RATE = 150.0;
const float STEERING_EXPO = 0.25;
const float RATE_KP = -0.8;
const float RATE_FF = 0.48;

const uint8_t MPU_ADDR = 0x68;
bool mpuConnected = false;
float gyroZOffset = 0.0;
float gyroZRate = 0.0;
float currentYaw = 0.0;
float targetYaw = 0.0;
unsigned long lastGyroTime = 0;
bool wasDrivingStraight = false;
const float GYRO_KP = -2.5;

int currentThrottle = 0;
int currentSteering = 0;

unsigned long lastPacketTime = 0;
const unsigned long FAILSAFE_TIMEOUT = 500;
bool isStopped = true;

// Shared serial input buffer.
// Drive packet: <throttle,steering>
// Other packets: !B1:1\n, !B2:0\n, !P:-100\n
char inputBuffer[32];
uint8_t bufferIndex = 0;
bool receivingDrivePacket = false;
bool receivingOtherPacket = false;

void setup() {
  Serial.begin(9600);
  BTSerial.begin(9600);
  Wire.begin();

  // Supported by current Arduino AVR Wire library versions.
  Wire.setWireTimeout(3000, true);

  pinMode(ENA, OUTPUT);
  pinMode(IN1, OUTPUT);
  pinMode(IN2, OUTPUT);
  pinMode(ENB, OUTPUT);
  pinMode(IN3, OUTPUT);
  pinMode(IN4, OUTPUT);

  pinMode(LED_PIN, OUTPUT);
  pinMode(HORN_PIN, OUTPUT);
  digitalWrite(LED_PIN, LOW);
  digitalWrite(HORN_PIN, LOW);

  cameraServo.attach(SERVO_PIN);
  setCameraPan(0);

  stopMotors();
  initMPU();

  lastPacketTime = millis();
  lastGyroTime = micros();

  Serial.println(F("System Ready"));
}

void loop() {
  readBluetooth();

  if (!isStopped && millis() - lastPacketTime > FAILSAFE_TIMEOUT) {
    stopMotors();
    currentThrottle = 0;
    currentSteering = 0;
    isStopped = true;
    wasDrivingStraight = false;
    digitalWrite(HORN_PIN, LOW);
  }

  if (!isStopped) {
    updateGyro();
    driveRobot();
  } else if (mpuConnected) {
    updateGyro();
    targetYaw = currentYaw;
    wasDrivingStraight = false;
  }
}

void readBluetooth() {
  while (BTSerial.available() > 0) {
    char c = (char)BTSerial.read();

    if (c == '<') {
      receivingDrivePacket = true;
      receivingOtherPacket = false;
      bufferIndex = 0;
      continue;
    }

    if (c == '!' && !receivingDrivePacket) {
      receivingOtherPacket = true;
      bufferIndex = 0;
      continue;
    }

    if (receivingDrivePacket) {
      if (c == '>') {
        inputBuffer[bufferIndex] = '\0';
        if (parseDrivePacket(inputBuffer)) {
          lastPacketTime = millis();
          isStopped = false;
        }
        receivingDrivePacket = false;
        bufferIndex = 0;
      } else {
        appendInput(c);
      }
      continue;
    }

    if (receivingOtherPacket) {
      if (c == '\n' || c == '\r') {
        inputBuffer[bufferIndex] = '\0';
        parseAccessoryPacket(inputBuffer);
        receivingOtherPacket = false;
        bufferIndex = 0;
      } else {
        appendInput(c);
      }
    }
  }
}

void appendInput(char c) {
  if (bufferIndex < sizeof(inputBuffer) - 1) {
    inputBuffer[bufferIndex++] = c;
  } else {
    // Discard an oversized/malformed packet.
    receivingDrivePacket = false;
    receivingOtherPacket = false;
    bufferIndex = 0;
  }
}

bool parseDrivePacket(char *data) {
  char *comma = strchr(data, ',');
  if (comma == NULL) return false;

  *comma = '\0';

  // Require numeric text on both sides of the comma.
  if (data[0] == '\0' || comma[1] == '\0') return false;

  currentThrottle = constrain(atoi(data), -255, 255);
  currentSteering = constrain(atoi(comma + 1), -255, 255);
  return true;
}

void parseAccessoryPacket(char *data) {
  // Button commands arrive as B1:1, B2:0, B3:1, or B4:0.
  if (data[0] == 'B') {
    char *colon = strchr(data, ':');
    if (colon == NULL) return;

    *colon = '\0';
    int button = atoi(data + 1);
    bool on = (atoi(colon + 1) != 0);

    switch (button) {
      case 1:
        digitalWrite(LED_PIN, on ? HIGH : LOW);
        break;

      case 2:
        digitalWrite(HORN_PIN, on ? HIGH : LOW);
        break;

      case 3:
        futureButton3 = on; // Reserved for future use.
        break;

      case 4:
        futureButton4 = on; // Reserved for future use.
        break;

      default:
        break;
    }
    return;
  }

  // Camera command arrives as P:-255 through P:255.
  if (data[0] == 'P' && data[1] == ':') {
    int value = constrain(atoi(data + 2), -255, 255);
    setCameraPan(value);
  }
}

void setCameraPan(int value) {
  cameraPan = constrain(value, -255, 255);
  int angle = map(cameraPan, -255, 255,
                  SERVO_LEFT_DEG, SERVO_RIGHT_DEG);
  cameraServo.write(constrain(angle, SERVO_LEFT_DEG, SERVO_RIGHT_DEG));
}

void initMPU() {
  Wire.beginTransmission(MPU_ADDR);
  Wire.write(0x6B);
  Wire.write(0);
  if (Wire.endTransmission() != 0) {
    mpuConnected = false;
    Serial.println(F("MPU6050 not detected - Standard RC mode"));
    return;
  }

  mpuConnected = true;
  Serial.println(F("MPU6050 detected - Keep still for calibration"));
  delay(300);

  long sum = 0;
  int validSamples = 0;

  for (int i = 0; i < 300; i++) {
    int16_t gz = readRawGyroZ();
    if (!Wire.getWireTimeoutFlag()) {
      sum += gz;
      validSamples++;
    } else {
      Wire.clearWireTimeoutFlag();
    }
    delay(3);
  }

  if (validSamples > 0) {
    gyroZOffset = (float)sum / validSamples;
    Serial.println(F("MPU6050 calibrated"));
  } else {
    mpuConnected = false;
    Serial.println(F("MPU6050 calibration failed"));
  }
}

int16_t readRawGyroZ() {
  Wire.beginTransmission(MPU_ADDR);
  Wire.write(0x47);
  if (Wire.endTransmission(false) != 0) return 0;

  Wire.requestFrom(MPU_ADDR, (uint8_t)2);
  if (Wire.available() == 2) {
    uint8_t highByte = Wire.read();
    uint8_t lowByte = Wire.read();
    return (int16_t)(((uint16_t)highByte << 8) | lowByte);
  }
  return 0;
}

void updateGyro() {
  if (!mpuConnected) return;

  unsigned long now = micros();
  float dt = (now - lastGyroTime) / 1000000.0f;
  lastGyroTime = now;

  int16_t rawZ = readRawGyroZ();

  if (Wire.getWireTimeoutFlag()) {
    Wire.clearWireTimeoutFlag();
    return;
  }

  gyroZRate = (rawZ - gyroZOffset) / 131.0f;

  if (abs((int)gyroZRate) > 0) {
    if (fabs(gyroZRate) > 0.8f) {
      currentYaw += gyroZRate * dt;
    } else {
      gyroZRate = 0;
    }
  }
}

void driveRobot() {
  int finalSteering = 0;
  bool isTurning = abs(currentSteering) > DEADZONE;
  bool drivingStraight =
      (!isTurning && abs(currentThrottle) > DEADZONE);

  if (isTurning) {
    float normSteer = currentSteering / 255.0f;
    float curvedSteer =
        (1.0f - STEERING_EXPO) * normSteer
        + STEERING_EXPO * normSteer * normSteer * normSteer;

    if (mpuConnected) {
      float targetRate = -curvedSteer * MAX_TURN_RATE;
      float ffOutput = curvedSteer * 255.0f * RATE_FF;
      float rateError = targetRate - gyroZRate;
      float rateCorrection = rateError * RATE_KP;

      finalSteering = constrain(
          (int)(ffOutput + rateCorrection), -255, 255);
    } else {
      finalSteering = (int)(curvedSteer * 255.0f * RATE_FF);
    }

    wasDrivingStraight = false;
    targetYaw = currentYaw;
  } else if (mpuConnected && drivingStraight) {
    if (!wasDrivingStraight) {
      targetYaw = currentYaw;
      wasDrivingStraight = true;
    }

    float error = targetYaw - currentYaw;
    finalSteering = constrain((int)(error * GYRO_KP), -100, 100);
  } else {
    wasDrivingStraight = false;
    targetYaw = currentYaw;
  }

  int leftSpeed =
      constrain(currentThrottle + finalSteering, -255, 255);
  int rightSpeed =
      constrain(currentThrottle - finalSteering, -255, 255);

  setMotor(ENA, IN1, IN2, leftSpeed,
           LEFT_MIN_FWD, LEFT_MIN_REV, LEFT_MAX_PWM);
  setMotor(ENB, IN3, IN4, rightSpeed,
           RIGHT_MIN_FWD, RIGHT_MIN_REV, RIGHT_MAX_PWM);
}

void setMotor(uint8_t enPin, uint8_t dir1, uint8_t dir2,
              int speed, uint8_t minFwd, uint8_t minRev,
              uint8_t maxPwm) {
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

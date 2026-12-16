#include <SoftwareSerial.h>
#include <Wire.h>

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

// --- STEERING SENSITIVITY SETTINGS ---
// Scales maximum turn speed (0.4 = 40% max turn power, 1.0 = 100% full spin)
//const float STEERING_SENSITIVITY = 0.50;

// Softens small stick movements (0.0 = linear, 0.5 = gentle center, 0.8 = very soft)
//const float STEERING_EXPO = 0.50;

// --- STEERING SENSITIVITY SETTINGS ---
// Lowered from 0.50 to 0.35 for a gentler max turn rate
const float STEERING_SENSITIVITY = 0.35;

// Raised from 0.50 to 0.60 for even finer control near the center of the stick
const float STEERING_EXPO = 0.60;


// --- MPU6050 DRIFT CORRECTION SETTINGS ---
const uint8_t MPU_ADDR = 0x68;
bool mpuConnected = false;
float gyroZOffset = 0.0;
float currentYaw = 0.0;
float targetYaw = 0.0;
unsigned long lastGyroTime = 0;

// Correction strength: Increase if it still drifts, decrease if it wobbles
// Flip to negative (-3.5) if robot spins in circles when MPU is connected
const float GYRO_KP = 3.5;
// -----------------------------------------

// Fixed buffer for fast, fragment-free serial parsing
const uint8_t MAX_BUFFER = 16;
char inputBuffer[MAX_BUFFER];
uint8_t bufferIndex = 0;
bool receiving = false;

int currentThrottle = 0;
int currentSteering = 0;

unsigned long lastPacketTime = 0;
const unsigned long FAILSAFE_TIMEOUT = 500;
bool isStopped = true;

void setup() {
  Serial.begin(9600);
  BTSerial.begin(9600);
  Wire.begin();
  Wire.setWireTimeout(3000, true); // Prevent I2C lockups from motor noise

  pinMode(ENA, OUTPUT);
  pinMode(IN1, OUTPUT);
  pinMode(IN2, OUTPUT);
  pinMode(ENB, OUTPUT);
  pinMode(IN3, OUTPUT);
  pinMode(IN4, OUTPUT);

  stopMotors();
  initMPU(); // Checks if MPU6050 is present and calibrates it

  lastPacketTime = millis();
  lastGyroTime = micros();
  Serial.println(F("System Ready"));
}

void loop() {
  // 1. Read incoming packets formatted as <throttle,steering>
  while (BTSerial.available() > 0) {
    char c = BTSerial.read();

    if (c == '<') {
      receiving = true;
      bufferIndex = 0;
    } else if (c == '>' && receiving) {
      inputBuffer[bufferIndex] = '\0';
      parseCommand(inputBuffer);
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

  // 2. Safety Failsafe: stop motors once if connection drops
  if (!isStopped && (millis() - lastPacketTime > FAILSAFE_TIMEOUT)) {
    stopMotors();
    currentThrottle = 0;
    currentSteering = 0;
    isStopped = true;
  }

  // 3. Update Gyro & Apply Motor Drive
  if (!isStopped) {
    updateGyro();
    driveRobot();
  } else if (mpuConnected) {
    // Keep tracking angle even when stopped so target stays fresh
    updateGyro();
    targetYaw = currentYaw;
  }
}

void initMPU() {
  Wire.beginTransmission(MPU_ADDR);
  Wire.write(0x6B); // PWR_MGMT_1 register
  Wire.write(0);    // Wake up MPU6050
  if (Wire.endTransmission() != 0) {
    mpuConnected = false;
    Serial.println(F("MPU6050 not detected - Running standard RC mode"));
    return;
  }

  mpuConnected = true;
  Serial.println(F("MPU6050 detected - Calibrating (Keep still)..."));
  delay(200);

  // Calibrate Z-axis gyro bias (200 samples)
  long sum = 0;
  int validSamples = 0;
  for (int i = 0; i < 200; i++) {
    int16_t gz = readRawGyroZ();
    if (!Wire.getWireTimeoutFlag()) {
      sum += gz;
      validSamples++;
    }
    delay(3);
  }

  if (validSamples > 0) {
    gyroZOffset = (float)sum / validSamples;
    Serial.println(F("MPU6050 Ready!"));
  } else {
    mpuConnected = false; // Disable if I2C failed during calibration
  }
}

int16_t readRawGyroZ() {
  Wire.beginTransmission(MPU_ADDR);
  Wire.write(0x47); // GYRO_ZOUT_H register
  if (Wire.endTransmission(false) != 0) return 0;

  Wire.requestFrom(MPU_ADDR, (uint8_t)2);
  if (Wire.available() == 2) {
    return (Wire.read() << 8) | Wire.read();
  }
  return 0;
}

void updateGyro() {
  if (!mpuConnected) return;

  unsigned long now = micros();
  float dt = (now - lastGyroTime) / 1000000.0;
  lastGyroTime = now;

  int16_t rawZ = readRawGyroZ();

  // If disconnected mid-run, gracefully disable timeout flag without crashing
  if (Wire.getWireTimeoutFlag()) {
    Wire.clearWireTimeoutFlag();
    return;
  }

  // Convert raw value to degrees/sec (default +-250 deg/s sensitivity = 131.0)
  float gyroZRate = (rawZ - gyroZOffset) / 131.0;

  // Ignore tiny sensor noise when stationary
  if (abs(gyroZRate) > 0.5) {
    currentYaw += gyroZRate * dt;
  }
}

void parseCommand(char* data) {
  char* commaPtr = strchr(data, ',');
  if (commaPtr == NULL) return;

  *commaPtr = '\0';
  currentThrottle = constrain(atoi(data), -255, 255);
  currentSteering = constrain(atoi(commaPtr + 1), -255, 255);
}

void driveRobot() {
  int finalSteering = 0;

  // Apply Expo + Sensitivity only when steering outside deadzone
  if (abs(currentSteering) > DEADZONE) {
    float normSteer = currentSteering / 255.0;
    float curvedSteer = (1.0 - STEERING_EXPO) * normSteer + STEERING_EXPO * (normSteer * normSteer * normSteer);
    finalSteering = (int)(curvedSteer * 255.0 * STEERING_SENSITIVITY);
  }

  // Apply Gyro Heading-Hold when driving straight
  if (mpuConnected) {
    if (abs(currentSteering) <= DEADZONE && abs(currentThrottle) > DEADZONE) {
      float error = targetYaw - currentYaw;
      int directionSign = (currentThrottle > 0) ? 1 : -1;
      finalSteering = constrain((int)(error * GYRO_KP * directionSign), -100, 100);
    } else {
      targetYaw = currentYaw;
    }
  }

  // Arcade drive mixing
  int leftSpeed  = constrain(currentThrottle + finalSteering, -255, 255);
  int rightSpeed = constrain(currentThrottle - finalSteering, -255, 255);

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

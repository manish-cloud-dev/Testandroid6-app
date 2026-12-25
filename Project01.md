Goal
- Develop an Android application and Arduino firmware for a remote-controlled robot with a camera stream.

Requirements
- Android app compatibility: Android 6.
- Drive control: Dual-pad interface for throttle (-255 to +255) and steering (-255 to +255).
- Camera: MJPEG stream from ESP32-CAM with an editable URL field.
- Camera control: Horizontal pan joystick (disabled by default) via a toggle switch.
- Function buttons: Four assignable buttons (LED, Horn, and two reserved).
- Packet formats:
    - Drive: `<throttle,steering>\n`
    - Buttons: `!Bx:y\n` (x: button ID 1-4, y: 1 for on/0 for off).
    - Camera Pan: `!P:value\n` (-255 to +255).
- Hardware: Arduino Uno, HC-05 Bluetooth module (9600 baud), L298N motor driver, MPU6050 gyro, and a servo for camera panning.

Key information
- Android App:
    - Implements MJPEG stream reading and Bluetooth SPP connection.
    - Stores camera URL in `SharedPreferences`.
    - Sends drive packets at ~25Hz.
    - `MjpegView.java` implements MJPEG boundary parsing, JPEG-marker parsing, and status logging.
    - App requires `android.permission.INTERNET` and `android:usesCleartextTraffic="true"` for camera streams.
- Arduino Firmware:
    - Uses MPU6050 for turn-rate control and heading-hold.
    - 500ms communication failsafe stops motors.
    - Pin Mapping: Motors ENA(5), IN1(2), IN2(3), ENB(6), IN3(4), IN4(7); Camera Servo(8); Horn(9); LED(12); BT Serial RX(10), TX(11).
    - Servo limits: 20° (Left), 90° (Center), 160° (Right).
- UI/Layout:
    - UI is built programmatically in `MainActivity.java`.
    - `AxisPad.java` handles drawing and touch logic for the joysticks.
    - Joystick sizing is managed via `LinearLayout.LayoutParams` weights in `MainActivity` and drawing scales/constants in `AxisPad`.

Decisions
- Camera URL used: `http://192.163.0.140:8087`.
- UI design updated based on a provided sketch to adjust relative sizes of the drive pads and the camera-pan pad.

Status
- Android and Arduino code provided.
- Drive, MPU6050, and Bluetooth connectivity verified working.
- Camera stream functionality verified working after adding internet permissions.
- User provided `MainActivity.java` for UI updates to match a specific design sketch.

Where we left off
- Update `MainActivity.java` and `AxisPad.java` to match the design sketch; `MainActivity.java` has been provided, `AxisPad.java` is pending.

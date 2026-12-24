package com.example.rcdualstick;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.content.Context;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class MainActivity extends Activity {
    private static final UUID SPP_UUID =
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final String PREFS = "rc_settings";
    private static final String URL_KEY = "camera_url";

    private BluetoothAdapter btAdapter;
    private BluetoothSocket btSocket;
    private OutputStream outStream;
    private volatile boolean connected = false;

    private TextView statusText, axesText;
    private EditText urlInput;
    private MjpegView cameraView;
    private AxisPad cameraPad;
    private Switch cameraSwitch;

    private volatile int throttle = 0, steering = 0;
    private volatile boolean cameraEnabled = false;
    private long lastDriveSendMs = 0;
    private final Object writeLock = new Object();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        btAdapter = BluetoothAdapter.getDefaultAdapter();
        requestBtPermissionIfNeeded();
        buildUi();
    }

    private void requestBtPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 31 &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 101);
        } else if (Build.VERSION.SDK_INT >= 23 &&
                Build.VERSION.SDK_INT < 31 &&
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.ACCESS_COARSE_LOCATION}, 102);
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(6), dp(10), dp(6));
        root.setBackgroundColor(Color.rgb(15, 23, 42));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(Color.rgb(30, 41, 59));

        statusText = new TextView(this);
        statusText.setText("● Disconnected");
        statusText.setTextColor(Color.RED);
        statusText.setTextSize(14);
        top.addView(statusText, new LinearLayout.LayoutParams(0, dp(48), 1));

        Button connect = new Button(this);
        connect.setText("Connect");
        connect.setOnClickListener(v -> {
            if (connected) disconnectBluetooth();
            else showPairedDevices();
        });
        top.addView(connect);
        root.addView(top);

        axesText = new TextView(this);
        axesText.setText("THR: 0   STR: 0");
        axesText.setTextColor(Color.CYAN);
        axesText.setGravity(Gravity.CENTER);
        root.addView(axesText, new LinearLayout.LayoutParams(-1, dp(28)));

        // Editable camera URL and stream controls.
        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);

        urlInput = new EditText(this);
        urlInput.setSingleLine(true);
        urlInput.setTextSize(13);
        urlInput.setHint("ESP32-CAM MJPEG URL");
        urlInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        urlInput.setText(prefs.getString(URL_KEY, ""));
        urlRow.addView(urlInput, new LinearLayout.LayoutParams(0, dp(48), 1));

        Button streamButton = new Button(this);
        streamButton.setText("Start");
        streamButton.setOnClickListener(v -> startCameraFromField());
        urlRow.addView(streamButton);
        root.addView(urlRow);

        cameraView = new MjpegView(this);
        cameraView.setBackgroundColor(Color.BLACK);
        cameraView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(cameraView, new LinearLayout.LayoutParams(-1, dp(150)));

        LinearLayout cameraRow = new LinearLayout(this);
        cameraRow.setGravity(Gravity.CENTER_VERTICAL);

        cameraSwitch = new Switch(this);
        cameraSwitch.setText("Camera servo");
        cameraSwitch.setTextColor(Color.WHITE);
        cameraSwitch.setChecked(false);
        cameraSwitch.setOnCheckedChangeListener((button, enabled) -> {
            cameraEnabled = enabled;
            if (cameraPad != null) {
                cameraPad.setEnabled(enabled);
                cameraPad.reset();
            }
            sendCameraPan(0);
        });
        cameraRow.addView(cameraSwitch);

        cameraPad = new AxisPad(this, false, value -> {
            if (cameraEnabled) sendCameraPan(value);
        });
        cameraPad.setEnabled(false);
        cameraRow.addView(cameraPad,
                new LinearLayout.LayoutParams(0, dp(66), 1));
        root.addView(cameraRow);

        LinearLayout driveRow = new LinearLayout(this);
        driveRow.setGravity(Gravity.CENTER);
        root.addView(driveRow, new LinearLayout.LayoutParams(-1, 0, 1));

        AxisPad throttlePad = new AxisPad(this, true, value -> {
            throttle = value;
            updateAxes();
            sendDrive(value == 0);
        });
        AxisPad steeringPad = new AxisPad(this, false, value -> {
            steering = value;
            updateAxes();
            sendDrive(value == 0);
        });

        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, -1, 1);
        p1.rightMargin = dp(5);
        driveRow.addView(throttlePad, p1);

        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, -1, 1);
        p2.leftMargin = dp(5);
        driveRow.addView(steeringPad, p2);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);

        Button led = makeButton("LED");
        Button horn = makeButton("Horn");
        Button future3 = makeButton("Future 3");
        Button future4 = makeButton("Future 4");

        led.setOnClickListener(v -> {
            boolean on = !Boolean.TRUE.equals(led.getTag());
            led.setTag(on);
            led.setText(on ? "LED ON" : "LED OFF");
            sendButton(1, on);
        });

        horn.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                sendButton(2, true);
                return true;
            }
            if (e.getAction() == MotionEvent.ACTION_UP ||
                    e.getAction() == MotionEvent.ACTION_CANCEL) {
                sendButton(2, false);
                return true;
            }
            return true;
        });

        future3.setOnClickListener(v -> sendButton(3, true));
        future4.setOnClickListener(v -> sendButton(4, true));

        addButton(buttons, led);
        addButton(buttons, horn);
        addButton(buttons, future3);
        addButton(buttons, future4);
        root.addView(buttons);

        setContentView(root);
    }

    private void startCameraFromField() {
        String streamUrl = urlInput.getText().toString().trim();
        if (streamUrl.isEmpty()) {
            toast("Enter the ESP32-CAM stream URL");
            return;
        }

        try {
            new URL(streamUrl);
        } catch (Exception e) {
            toast("Enter a valid URL, including http:// or https://");
            return;
        }

        ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(urlInput.getWindowToken(), 0);

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(URL_KEY, streamUrl).apply();

        cameraView.startStream(streamUrl);
    }

    private Button makeButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(10);
        return b;
    }

    private void addButton(LinearLayout row, Button b) {
        LinearLayout.LayoutParams p =
                new LinearLayout.LayoutParams(0, dp(50), 1);
        p.leftMargin = dp(2);
        p.rightMargin = dp(2);
        row.addView(b, p);
    }

    private void updateAxes() {
        axesText.setText("THR: " + throttle + "   STR: " + steering);
    }

    private void showPairedDevices() {
        if (btAdapter == null) {
            toast("Bluetooth not supported");
            return;
        }

        if (Build.VERSION.SDK_INT >= 31 &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                        != PackageManager.PERMISSION_GRANTED) {
            requestBtPermissionIfNeeded();
            toast("Grant Bluetooth permission, then tap Connect again");
            return;
        }

        if (!btAdapter.isEnabled()) {
            toast("Enable Bluetooth in Android settings");
            return;
        }

        Set<BluetoothDevice> paired = btAdapter.getBondedDevices();
        if (paired == null || paired.isEmpty()) {
            toast("Pair the HC-05 in Android Bluetooth settings first");
            return;
        }

        List<BluetoothDevice> devices = new ArrayList<>(paired);
        String[] names = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) {
            names[i] = devices.get(i).getName() + "\n" +
                    devices.get(i).getAddress();
        }

        new AlertDialog.Builder(this)
                .setTitle("Select paired device")
                .setItems(names, (dialog, which) -> connect(devices.get(which)))
                .show();
    }

    private void connect(BluetoothDevice device) {
        statusText.setText("● Connecting...");
        new Thread(() -> {
            BluetoothSocket socket = null;
            try {
                socket = device.createRfcommSocketToServiceRecord(SPP_UUID);
                socket.connect();
                OutputStream stream = socket.getOutputStream();
                BluetoothSocket connectedSocket = socket;

                runOnUiThread(() -> {
                    btSocket = connectedSocket;
                    outStream = stream;
                    connected = true;
                    statusText.setText("● Connected: " + device.getName());
                    statusText.setTextColor(Color.GREEN);
                    sendDrive(true);
                });
            } catch (Exception e) {
                if (socket != null) {
                    try { socket.close(); } catch (IOException ignored) {}
                }
                runOnUiThread(() -> {
                    connected = false;
                    statusText.setText("● Connection failed");
                    statusText.setTextColor(Color.RED);
                    toast("Could not connect to HC-05");
                });
            }
        }).start();
    }

    private void disconnectBluetooth() {
        connected = false;
        synchronized (writeLock) {
            try {
                if (btSocket != null) btSocket.close();
            } catch (IOException ignored) {}
            btSocket = null;
            outStream = null;
        }
        statusText.setText("● Disconnected");
        statusText.setTextColor(Color.RED);
    }

    // Keep this format compatible with the current Arduino sketch.
    private void sendDrive(boolean immediate) {
        if (!connected) return;
        long now = System.currentTimeMillis();
        if (!immediate && now - lastDriveSendMs < 40) return;
        lastDriveSendMs = now;
        //sendRaw("<" + throttle + "," + steering + ">\\n");
        sendRaw("<" + throttle + "," + steering + ">\n");

    }

    // Reserved formats; current Arduino sketch ignores these.
    private void sendButton(int id, boolean on) {
       // sendRaw("!B" + id + ":" + (on ? "1" : "0") + "\\n");
        sendRaw("!B" + id + ":" + (on ? "1" : "0") + "\n");


    }

    private void sendCameraPan(int value) {
        if (!cameraEnabled) value = 0;
       // sendRaw("!P:" + value + "\\n");
       sendRaw("!P:" + value + "\n");

        
    }

    private void sendRaw(String data) {
        if (!connected || outStream == null) return;
        synchronized (writeLock) {
            try {
                outStream.write(data.getBytes("US-ASCII"));
                outStream.flush();
            } catch (IOException e) {
                runOnUiThread(this::disconnectBluetooth);
            }
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onDestroy() {
        if (cameraView != null) cameraView.stopStream();
        disconnectBluetooth();
        super.onDestroy();
    }

    private static class AxisPad extends View {
        interface Listener { void changed(int value); }

        private final boolean vertical;
        private final Listener listener;
        private final Paint card = new Paint(3);
        private final Paint track = new Paint(3);
        private final Paint thumb = new Paint(3);
        private final Paint text = new Paint(3);
        private float pos = 0;

        AxisPad(Activity activity, boolean vertical, Listener listener) {
            super(activity);
            this.vertical = vertical;
            this.listener = listener;
            card.setColor(Color.rgb(30, 41, 59));
            track.setColor(Color.rgb(15, 23, 42));
            thumb.setColor(Color.rgb(6, 182, 212));
            text.setColor(Color.WHITE);
            text.setTextSize(13 * getResources().getDisplayMetrics().density);
            text.setTextAlign(Paint.Align.CENTER);
        }

        void reset() {
            pos = 0;
            invalidate();
            listener.changed(0);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2;
            c.drawRoundRect(new RectF(0, 0, w, h), 22, 22, card);

            if (vertical) {
                float th = h * .68f;
                c.drawRoundRect(new RectF(cx - 20, cy - th / 2,
                        cx + 20, cy + th / 2), 20, 20, track);
                c.drawText("FORWARD +", cx, 20, text);
                c.drawText("REVERSE -", cx, h - 7, text);
                c.drawCircle(cx, cy - pos * Math.max(1, th / 2 - 24), 24, thumb);
            } else {
                float tw = w * .7f;
                c.drawRoundRect(new RectF(cx - tw / 2, cy - 17,
                        cx + tw / 2, cy + 17), 17, 17, track);
                c.drawText("LEFT -", 36, cy - 24, text);
                c.drawText("RIGHT +", w - 36, cy - 24, text);
                c.drawCircle(cx + pos * Math.max(1, tw / 2 - 24), cy, 24, thumb);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return true;

            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN ||
                    action == MotionEvent.ACTION_MOVE) {
                if (vertical) {
                    float travel = Math.max(1, getHeight() * .34f - 24);
                    pos = (getHeight() / 2f - e.getY()) / travel;
                } else {
                    float travel = Math.max(1, getWidth() * .35f - 24);
                    pos = (e.getX() - getWidth() / 2f) / travel;
                }
                pos = Math.max(-1, Math.min(1, pos));
                invalidate();
                listener.changed(Math.round(pos * 255));
                return true;
            }

            if (action == MotionEvent.ACTION_UP ||
                    action == MotionEvent.ACTION_CANCEL) {
                pos = 0;
                invalidate();
                listener.changed(0);
                return true;
            }
            return true;
        }
    }

    private static class MjpegView extends ImageView {
        private volatile boolean running;
        private volatile HttpURLConnection connection;
        private Thread worker;
        private final Handler ui = new Handler(Looper.getMainLooper());

        MjpegView(Activity activity) { super(activity); }

        void startStream(String address) {
            stopStream();
            running = true;

            worker = new Thread(() -> {
                while (running) {
                    try {
                        connection = (HttpURLConnection)
                                new URL(address).openConnection();
                        connection.setConnectTimeout(5000);
                        connection.setReadTimeout(10000);
                        connection.setUseCaches(false);
                        connection.connect();

                        BufferedInputStream in = new BufferedInputStream(
                                connection.getInputStream());
                        ByteArrayOutputStream frame = new ByteArrayOutputStream();
                        boolean readingFrame = false;
                        int previous = -1, current;

                        while (running && (current = in.read()) != -1) {
                            if (!readingFrame) {
                                if (previous == 0xFF && current == 0xD8) {
                                    frame.reset();
                                    frame.write(0xFF);
                                    frame.write(0xD8);
                                    readingFrame = true;
                                }
                            } else {
                                frame.write(current);
                                if (previous == 0xFF && current == 0xD9) {
                                    byte[] bytes = frame.toByteArray();
                                    Bitmap bitmap = BitmapFactory.decodeByteArray(
                                            bytes, 0, bytes.length);
                                    if (bitmap != null) {
                                        ui.post(() -> setImageBitmap(bitmap));
                                    }
                                    readingFrame = false;
                                }
                            }
                            previous = current;
                        }
                        in.close();
                    } catch (Exception ignored) {
                        try { Thread.sleep(1500); }
                        catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    } finally {
                        if (connection != null) {
                            connection.disconnect();
                            connection = null;
                        }
                    }
                }
            });
            worker.start();
        }

        void stopStream() {
            running = false;
            if (connection != null) connection.disconnect();
            if (worker != null) worker.interrupt();
        }
    }
}

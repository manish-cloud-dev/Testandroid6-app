package com.example.rcdualstick;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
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

    private TextView statusText;
    private TextView axesText;
    private EditText urlInput;
    private MjpegView cameraView;
    private AxisPad cameraPad;
    private Switch cameraSwitch;

    private volatile int throttle = 0;
    private volatile int steering = 0;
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
        root.setPadding(dp(8), dp(6), dp(8), dp(6));
        root.setBackgroundColor(Color.rgb(15, 23, 42));

        // Top row: connection status and compact circular accessory buttons.
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(Color.rgb(30, 41, 59));

        statusText = new TextView(this);
        statusText.setText("● Disconnected");
        statusText.setTextColor(Color.RED);
        statusText.setTextSize(12);
        top.addView(statusText,
                new LinearLayout.LayoutParams(0, dp(44), 1));

        Button connect = new Button(this);
        connect.setText("BT");
        connect.setTextSize(11);
        connect.setOnClickListener(v -> {
            if (connected) {
                disconnectBluetooth();
            } else {
                showPairedDevices();
            }
        });
        top.addView(connect,
                new LinearLayout.LayoutParams(dp(52), dp(44)));

        View spacer = new View(this);
        top.addView(spacer,
                new LinearLayout.LayoutParams(dp(6), 1));

        TextView led = makeRoundButton("●", "LED toggle");
        TextView horn = makeRoundButton("♪", "Horn");
        TextView future3 = makeRoundButton("3", "Reserved button 3");
        TextView future4 = makeRoundButton("4", "Reserved button 4");

        led.setOnClickListener(v -> {
            boolean on = !Boolean.TRUE.equals(led.getTag());
            led.setTag(on);
            led.setTextColor(on ? Color.YELLOW : Color.WHITE);
            sendButton(1, on);
        });

        horn.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();

            if (action == MotionEvent.ACTION_DOWN) {
                horn.setTextColor(Color.rgb(6, 182, 212));
                sendButton(2, true);
                return true;
            } else if (action == MotionEvent.ACTION_UP ||
                    action == MotionEvent.ACTION_CANCEL) {
                horn.setTextColor(Color.WHITE);
                sendButton(2, false);
                return true;
            }

            return true;
        });

        future3.setOnClickListener(v -> sendButton(3, true));
        future4.setOnClickListener(v -> sendButton(4, true));

        top.addView(led);
        top.addView(horn);
        top.addView(future3);
        top.addView(future4);
        root.addView(top);

        axesText = new TextView(this);
        axesText.setText("THR: 0    STR: 0");
        axesText.setTextColor(Color.CYAN);
        axesText.setTextSize(12);
        axesText.setGravity(Gravity.CENTER);
        root.addView(axesText,
                new LinearLayout.LayoutParams(-1, dp(26)));

        // Main row: throttle pad | camera panel | steering pad.
        LinearLayout main = new LinearLayout(this);
        main.setGravity(Gravity.CENTER);
        root.addView(main,
                new LinearLayout.LayoutParams(-1, 0, 1));

        AxisPad throttlePad = new AxisPad(this, true, value -> {
            throttle = value;
            updateAxes();
            sendDrive(value == 0);
        });

        LinearLayout.LayoutParams leftParams =
                new LinearLayout.LayoutParams(0, -1, 0.85f);
        leftParams.rightMargin = dp(5);
        main.addView(throttlePad, leftParams);

        LinearLayout cameraPanel = new LinearLayout(this);
        cameraPanel.setOrientation(LinearLayout.VERTICAL);
        cameraPanel.setGravity(Gravity.CENTER);

        LinearLayout.LayoutParams cameraParams =
                new LinearLayout.LayoutParams(0, -1, 1.5f);
        cameraParams.leftMargin = dp(3);
        cameraParams.rightMargin = dp(3);
        main.addView(cameraPanel, cameraParams);

        // Editable ESP32-CAM URL and stream start button.
        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);

        urlInput = new EditText(this);
        urlInput.setSingleLine(true);
        urlInput.setTextSize(12);
        urlInput.setHint("ESP32-CAM URL");
        urlInput.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_URI);

        SharedPreferences prefs =
                getSharedPreferences(PREFS, MODE_PRIVATE);
        urlInput.setText(prefs.getString(URL_KEY, ""));

        urlRow.addView(urlInput,
                new LinearLayout.LayoutParams(0, dp(46), 1));

        Button streamButton = new Button(this);
        streamButton.setText("Start");
        streamButton.setTextSize(11);
        streamButton.setOnClickListener(v -> startCameraFromField());
        urlRow.addView(streamButton);

        cameraPanel.addView(urlRow);

        cameraView = new MjpegView(this);
        cameraView.setBackgroundColor(Color.BLACK);
        cameraView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        cameraPanel.addView(cameraView,
                new LinearLayout.LayoutParams(-1, 0, 1));

        // Pan control is disabled until its switch is enabled.
        LinearLayout panRow = new LinearLayout(this);
        panRow.setGravity(Gravity.CENTER_VERTICAL);

        cameraSwitch = new Switch(this);
        cameraSwitch.setText("Pan");
        cameraSwitch.setTextColor(Color.WHITE);
        cameraSwitch.setTextSize(12);
        cameraSwitch.setChecked(false);
        panRow.addView(cameraSwitch);

        cameraPad = new AxisPad(this, false, value -> {
            if (cameraEnabled) {
                sendCameraPan(value);
            }
        });
        cameraPad.setEnabled(false);
        panRow.addView(cameraPad,
                new LinearLayout.LayoutParams(0, dp(58), 1));

        cameraSwitch.setOnCheckedChangeListener((button, enabled) -> {
            cameraEnabled = enabled;
            cameraPad.setEnabled(enabled);
            cameraPad.reset();
            sendCameraPan(0);
        });

        cameraPanel.addView(panRow);

        AxisPad steeringPad = new AxisPad(this, false, value -> {
            steering = value;
            updateAxes();
            sendDrive(value == 0);
        });

        LinearLayout.LayoutParams rightParams =
                new LinearLayout.LayoutParams(0, -1, 0.85f);
        rightParams.leftMargin = dp(5);
        main.addView(steeringPad, rightParams);

        setContentView(root);
    }

    private TextView makeRoundButton(String symbol, String description) {
        TextView button = new TextView(this);
        button.setText(symbol);
        button.setTextColor(Color.WHITE);
        button.setTextSize(18);
        button.setGravity(Gravity.CENTER);
        button.setContentDescription(description);
        button.setFocusable(true);
        button.setBackground(
                roundButtonBackground(Color.rgb(51, 65, 85)));

        LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(dp(42), dp(42));
        params.leftMargin = dp(3);
        params.rightMargin = dp(3);
        button.setLayoutParams(params);

        return button;
    }

    private GradientDrawable roundButtonBackground(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(color);
        shape.setStroke(dp(1), Color.rgb(100, 116, 139));
        return shape;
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

        InputMethodManager imm = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(urlInput.getWindowToken(), 0);
        }

        getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit()
                .putString(URL_KEY, streamUrl)
                .apply();

        cameraView.startStream(streamUrl);
    }

    private void updateAxes() {
        axesText.setText("THR: " + throttle + "    STR: " + steering);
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
            names[i] = devices.get(i).getName()
                    + "\n" + devices.get(i).getAddress();
        }

        new AlertDialog.Builder(this)
                .setTitle("Select paired device")
                .setItems(names,
                        (dialog, which) -> connect(devices.get(which)))
                .show();
    }

    private void connect(BluetoothDevice device) {
        statusText.setText("● Connecting...");
        statusText.setTextColor(Color.YELLOW);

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
                    statusText.setText(
                            "● Connected: " + device.getName());
                    statusText.setTextColor(Color.GREEN);
                    sendDrive(true);
                });
            } catch (Exception e) {
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                    }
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
                if (btSocket != null) {
                    btSocket.close();
                }
            } catch (IOException ignored) {
            }

            btSocket = null;
            outStream = null;
        }

        statusText.setText("● Disconnected");
        statusText.setTextColor(Color.RED);
    }
    // Sends drive packets at approximately 25 Hz.
    private void sendDrive(boolean immediate) {
        if (!connected) {
            return;
        }

        long now = System.currentTimeMillis();
        if (!immediate && now - lastDriveSendMs < 40) {
            return;
        }

        lastDriveSendMs = now;
        sendRaw("<" + throttle + "," + steering + ">\n");
    }

    private void sendButton(int id, boolean on) {
        sendRaw("!B" + id + ":" + (on ? "1" : "0") + "\n");
    }

    private void sendCameraPan(int value) {
        if (!cameraEnabled) {
            value = 0;
        }

        sendRaw("!P:" + value + "\n");
    }

    private void sendRaw(String data) {
        if (!connected || outStream == null) {
            return;
        }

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
        return (int) (value
                * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onDestroy() {
        if (cameraView != null) {
            cameraView.stopStream();
        }

        disconnectBluetooth();
        super.onDestroy();
    }

    private static class AxisPad extends View {
        interface Listener {
            void changed(int value);
        }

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
            text.setTextSize(
                    13 * getResources().getDisplayMetrics().density);
            text.setTextAlign(Paint.Align.CENTER);
        }

        void reset() {
            pos = 0;
            invalidate();
            listener.changed(0);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float width = getWidth();
            float height = getHeight();
            float cx = width / 2;
            float cy = height / 2;

            canvas.drawRoundRect(
                    new RectF(0, 0, width, height),
                    22, 22, card);

            if (vertical) {
                float trackHeight = height * 0.68f;

                canvas.drawRoundRect(
                        new RectF(
                                cx - 20,
                                cy - trackHeight / 2,
                                cx + 20,
                                cy + trackHeight / 2),
                        20, 20, track);

                canvas.drawText("FORWARD +", cx, 20, text);
                canvas.drawText("REVERSE -", cx, height - 7, text);

                float travel = Math.max(1, trackHeight / 2 - 24);
                canvas.drawCircle(
                        cx - pos * travel, cy, 24, thumb);
            } else {
                float trackWidth = width * 0.70f;

                canvas.drawRoundRect(
                        new RectF(
                                cx - trackWidth / 2,
                                cy - 17,
                                cx + trackWidth / 2,
                                cy + 17),
                        17, 17, track);

                canvas.drawText("LEFT -", 36, cy - 24, text);
                canvas.drawText("RIGHT +", width - 36, cy - 24, text);

                float travel = Math.max(1, trackWidth / 2 - 24);
                canvas.drawCircle(
                        cx + pos * travel, cy, 24, thumb);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!isEnabled()) {
                return true;
            }

            int action = event.getActionMasked();

            if (action == MotionEvent.ACTION_DOWN ||
                    action == MotionEvent.ACTION_MOVE) {
                if (vertical) {
                    float travel = Math.max(
                            1, getHeight() * 0.34f - 24);
                    pos = (getHeight() / 2f - event.getY()) / travel;
                } else {
                    float travel = Math.max(
                            1, getWidth() * 0.35f - 24);
                    pos = (event.getX() - getWidth() / 2f) / travel;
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
        private final Handler ui =
                new Handler(Looper.getMainLooper());

        MjpegView(Activity activity) {
            super(activity);
        }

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

                        BufferedInputStream in =
                                new BufferedInputStream(
                                        connection.getInputStream());
                        ByteArrayOutputStream frame =
                                new ByteArrayOutputStream();

                        boolean readingFrame = false;
                        int previous = -1;
                        int current;

                        while (running &&
                                (current = in.read()) != -1) {
                            if (!readingFrame) {
                                if (previous == 0xFF &&
                                        current == 0xD8) {
                                    frame.reset();
                                    frame.write(0xFF);
                                    frame.write(0xD8);
                                    readingFrame = true;
                                }
                            } else {
                                frame.write(current);

                                if (previous == 0xFF &&
                                        current == 0xD9) {
                                    byte[] bytes = frame.toByteArray();
                                    Bitmap bitmap =
                                            BitmapFactory.decodeByteArray(
                                                    bytes, 0, bytes.length);

                                    if (bitmap != null) {
                                        ui.post(() ->
                                                setImageBitmap(bitmap));
                                    }

                                    readingFrame = false;
                                }
                            }

                            previous = current;
                        }

                        in.close();
                    } catch (Exception ignored) {
                        try {
                            Thread.sleep(1500);
                        } catch (InterruptedException e) {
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

            if (connection != null) {
                connection.disconnect();
            }

            if (worker != null) {
                worker.interrupt();
            }
        }
    }
}

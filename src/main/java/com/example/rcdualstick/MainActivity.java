package com.example.rcdualstick;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class MainActivity extends Activity {

    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private BluetoothAdapter btAdapter;
    private BluetoothSocket btSocket;
    private OutputStream outStream;
    private boolean isConnected = false;

    private TextView statusText;
    private TextView telemetryText;
    private Button connectBtn;

    private int throttleVal = 0; // -255 (Backward) to +255 (Forward)
    private int steeringVal = 0; // -255 (Left) to +255 (Right)
    private long lastSendTime = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Request Android 6.0 Location permission required for Bluetooth discovery/access
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_COARSE_LOCATION}, 101);
        }

        btAdapter = BluetoothAdapter.getDefaultAdapter();
        buildUI();
    }

    private void buildUI() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0F172A")); // Dark slate background
        root.setPadding(32, 24, 32, 24);

        // --- TOP STATUS BAR ---
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Color.parseColor("#1E293B"));
        topBar.setPadding(24, 16, 24, 16);

        statusText = new TextView(this);
        statusText.setText("● Disconnected");
        statusText.setTextColor(Color.parseColor("#F87171"));
        statusText.setTextSize(16);
        statusText.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        telemetryText = new TextView(this);
        telemetryText.setText("THR: 0   |   STR: 0");
        telemetryText.setTextColor(Color.parseColor("#38BDF8"));
        telemetryText.setTextSize(18);
        telemetryText.setGravity(Gravity.CENTER);
        telemetryText.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.5f));

        connectBtn = new Button(this);
        connectBtn.setText("Connect HC-05");
        connectBtn.setBackgroundColor(Color.parseColor("#06B6D4"));
        connectBtn.setTextColor(Color.WHITE);
        connectBtn.setPadding(32, 12, 32, 12);
        connectBtn.setOnClickListener(v -> {
            if (isConnected) {
                disconnectBluetooth();
            } else {
                showPairedDevicesDialog();
            }
        });

        topBar.addView(statusText);
        topBar.addView(telemetryText);
        topBar.addView(connectBtn);
        root.addView(topBar);

        // --- DUAL 2-WAY PAD AREA ---
        LinearLayout padsContainer = new LinearLayout(this);
        padsContainer.setOrientation(LinearLayout.HORIZONTAL);
        padsContainer.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams containerParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        containerParams.topMargin = 24;
        padsContainer.setLayoutParams(containerParams);

        // Left Thumb: Vertical 2-Way Pad (Forward / Backward Speed)
        TwoWayPadView leftPad = new TwoWayPadView(this, true, val -> {
            throttleVal = val;
            sendControlPacket(val == 0);
        });
        LinearLayout.LayoutParams leftParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        leftParams.rightMargin = 24;
        leftPad.setLayoutParams(leftParams);

        // Right Thumb: Horizontal 2-Way Pad (Left / Right Steering)
        TwoWayPadView rightPad = new TwoWayPadView(this, false, val -> {
            steeringVal = val;
            sendControlPacket(val == 0);
        });
        LinearLayout.LayoutParams rightParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        rightParams.leftMargin = 24;
        rightPad.setLayoutParams(rightParams);

        padsContainer.addView(leftPad);
        padsContainer.addView(rightPad);
        root.addView(padsContainer);

        setContentView(root);
    }

    private void showPairedDevicesDialog() {
        if (btAdapter == null) {
            Toast.makeText(this, "Bluetooth not supported", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!btAdapter.isEnabled()) {
            Toast.makeText(this, "Please enable Bluetooth in Android Settings first", Toast.LENGTH_LONG).show();
            return;
        }

        Set<BluetoothDevice> pairedDevices = btAdapter.getBondedDevices();
        if (pairedDevices == null || pairedDevices.isEmpty()) {
            Toast.makeText(this, "No paired devices found. Pair HC-05 in Android Bluetooth settings (PIN: 1234).", Toast.LENGTH_LONG).show();
            return;
        }

        List<BluetoothDevice> deviceList = new ArrayList<>(pairedDevices);
        String[] deviceNames = new String[deviceList.size()];
        for (int i = 0; i < deviceList.size(); i++) {
            deviceNames[i] = deviceList.get(i).getName() + "\n" + deviceList.get(i).getAddress();
        }

        new AlertDialog.Builder(this)
                .setTitle("Select HC-05 Module")
                .setItems(deviceNames, (dialog, which) -> connectToDevice(deviceList.get(which)))
                .show();
    }

    private void connectToDevice(BluetoothDevice device) {
        statusText.setText("● Connecting...");
        statusText.setTextColor(Color.parseColor("#FBBF24"));

        new Thread(() -> {
            try {
                btSocket = device.createRfcommSocketToServiceRecord(SPP_UUID);
                btSocket.connect();
                outStream = btSocket.getOutputStream();
                isConnected = true;

                runOnUiThread(() -> {
                    statusText.setText("● Connected: " + device.getName());
                    statusText.setTextColor(Color.parseColor("#34D399"));
                    connectBtn.setText("Disconnect");
                    connectBtn.setBackgroundColor(Color.parseColor("#EF4444"));
                });
            } catch (IOException e) {
                isConnected = false;
                runOnUiThread(() -> {
                    statusText.setText("● Connection Failed");
                    statusText.setTextColor(Color.parseColor("#F87171"));
                    Toast.makeText(this, "Failed to connect: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                });
            }
        }).start();
    }

    private void disconnectBluetooth() {
        isConnected = false;
        try {
            if (btSocket != null) btSocket.close();
        } catch (IOException ignored) {}
        statusText.setText("● Disconnected");
        statusText.setTextColor(Color.parseColor("#F87171"));
        connectBtn.setText("Connect HC-05");
        connectBtn.setBackgroundColor(Color.parseColor("#06B6D4"));
    }

    private void sendControlPacket(boolean forceImmediate) {
        telemetryText.setText(String.format("THR: %d   |   STR: %d", throttleVal, steeringVal));

        if (!isConnected || outStream == null) return;

        long now = System.currentTimeMillis();
        // Throttle updates to ~25Hz (every 40ms) unless returning to 0 (immediate stop)
        if (!forceImmediate && (now - lastSendTime < 40)) return;
        lastSendTime = now;

        String packet = "<" + throttleVal + "," + steeringVal + ">\n";
        try {
            outStream.write(packet.getBytes());
        } catch (IOException e) {
            runOnUiThread(this::disconnectBluetooth);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        disconnectBluetooth();
    }

    // --- CUSTOM 2-WAY ROCKER PAD VIEW ---
    private static class TwoWayPadView extends View {
        interface OnAxisChangedListener {
            void onChanged(int value); // -255 to +255
        }

        private final boolean isVertical;
        private final OnAxisChangedListener listener;
        private float normalizedPos = 0f; // -1.0 to +1.0

        private final Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public TwoWayPadView(Context context, boolean isVertical, OnAxisChangedListener listener) {
            super(context);
            this.isVertical = isVertical;
            this.listener = listener;

            cardPaint.setColor(Color.parseColor("#1E293B"));
            trackPaint.setColor(Color.parseColor("#0F172A"));
            thumbPaint.setColor(Color.parseColor("#06B6D4"));
            textPaint.setColor(Color.parseColor("#94A3B8"));
            textPaint.setTextSize(34f);

textPaint.setTextAlign(Paint.Align.CENTER);
}
@Override
protected void onDraw(Canvas canvas) {
super.onDraw(canvas);
float w = getWidth();
float h = getHeight();
// Outer rounded card
canvas.drawRoundRect(new RectF(0, 0, w, h), 36f, 36f, cardPaint);
float cx = w / 2f;
float cy = h / 2f;
if (isVertical) {
float trackW = 120f;
float trackH = h * 0.72f;
float top = cy - trackH / 2f;
float bottom = cy + trackH / 2f;
canvas.drawRoundRect(new RectF(cx - trackW / 2f, top, cx + trackW / 2f, bottom), 60f, 60f, trackPaint);
canvas.drawText("FORWARD (+)", cx, top - 24f, textPaint);
canvas.drawText("REVERSE (-)", cx, bottom + 48f, textPaint);
float travel = (trackH / 2f) - 55f;
float thumbY = cy - (normalizedPos * travel);
canvas.drawCircle(cx, thumbY, 55f, thumbPaint);
} else {
float trackW = w * 0.72f;
float trackH = 120f;
float left = cx - trackW / 2f;
float right = cx + trackW / 2f;
canvas.drawRoundRect(new RectF(left, cy - trackH / 2f, right, cy + trackH / 2f), 60f, 60f, trackPaint);
canvas.drawText("LEFT (-)", left + 40f, cy - 85f, textPaint);
canvas.drawText("RIGHT (+)", right - 40f, cy - 85f, textPaint);
float travel = (trackW / 2f) - 55f;
float thumbX = cx + (normalizedPos * travel);
canvas.drawCircle(thumbX, cy, 55f, thumbPaint);
}
}
@Override
public boolean onTouchEvent(MotionEvent event) {
int action = event.getActionMasked();
if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
if (isVertical) {
float trackH = getHeight() * 0.72f;
float travel = (trackH / 2f) - 55f;
float dy = (getHeight() / 2f) - event.getY();
normalizedPos = Math.max(-1f, Math.min(1f, dy / travel));
} else {
float trackW = getWidth() * 0.72f;
float travel = (trackW / 2f) - 55f;
float dx = event.getX() - (getWidth() / 2f);
normalizedPos = Math.max(-1f, Math.min(1f, dx / travel));
}
invalidate();
listener.onChanged(Math.round(normalizedPos * 255));
return true;
} else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
normalizedPos = 0f;
invalidate();
listener.onChanged(0);
return true;
}
return super.onTouchEvent(event);
}
}
    }

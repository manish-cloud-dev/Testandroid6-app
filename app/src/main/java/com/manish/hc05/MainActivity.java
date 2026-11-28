package com.manish.hc05;

import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;
import java.io.OutputStream;
import java.util.Set;
import java.util.UUID;

public class MainActivity extends Activity {
    private BluetoothSocket socket;
    private OutputStream outStream;
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);

        Button btnConnect = new Button(this);
        btnConnect.setText("Connect to Paired HC-05");
        btnConnect.setOnClickListener(v -> connectHC05());

        Button btnOn = new Button(this);
        btnOn.setText("Send '1' (ON)");
        btnOn.setOnClickListener(v -> sendData("1"));

        Button btnOff = new Button(this);
        btnOff.setText("Send '0' (OFF)");
        btnOff.setOnClickListener(v -> sendData("0"));

        layout.addView(btnConnect);
        layout.addView(btnOn);
        layout.addView(btnOff);
        setContentView(layout);
    }

    private void connectHC05() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            Set<BluetoothDevice> paired = adapter.getBondedDevices();
            for (BluetoothDevice device : paired) {
                if (device.getName().contains("HC-05")) {
                    socket = device.createRfcommSocketToServiceRecord(SPP_UUID);
                    socket.connect();
                    outStream = socket.getOutputStream();
                    Toast.makeText(this, "Connected to HC-05!", Toast.LENGTH_SHORT).show();
                    return;
                }
            }
            Toast.makeText(this, "Pair HC-05 in Phone Settings first", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void sendData(String msg) {
        try {
            if (outStream != null) {
                outStream.write(msg.getBytes());
            }
        } catch (Exception e) {
            Toast.makeText(this, "Send failed", Toast.LENGTH_SHORT).show();
        }
    }
}

package com.example.rcdualstick;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class MjpegView extends ImageView {
    private volatile boolean running;
    private volatile HttpURLConnection connection;
    private Thread worker;
    private final Handler ui = new Handler(Looper.getMainLooper());

    public MjpegView(Activity activity) {
        super(activity);
    }

    public void startStream(String address) {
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
                    int previous = -1;
                    int current;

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

    public void stopStream() {
        running = false;

        if (connection != null) {
            connection.disconnect();
        }

        if (worker != null) {
            worker.interrupt();
        }
    }
}

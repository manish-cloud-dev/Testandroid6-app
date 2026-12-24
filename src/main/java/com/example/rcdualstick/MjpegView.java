package com.example.rcdualstick;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.ImageView;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

public class MjpegView extends ImageView {
    private static final String TAG = "MjpegView";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private volatile boolean running;
    private volatile long generation;

    // Used by stopStream() to interrupt the active worker and connection.
    private volatile HttpURLConnection connection;
    private volatile Thread worker;

    public MjpegView(Activity activity) {
        super(activity);
    }

    public void startStream(String address) {
        stopStream();

        final long streamGeneration;
        final Thread streamWorker;

        synchronized (lock) {
            streamGeneration = ++generation;
            running = true;

            streamWorker = new Thread(
                    () -> readStream(address, streamGeneration),
                    "MjpegView-Worker"
            );

            worker = streamWorker;
        }

        streamWorker.start();
    }

    private void readStream(String address, long streamGeneration) {
        while (isCurrentStream(streamGeneration)) {
            HttpURLConnection localConnection = null;
            BufferedInputStream input = null;

            try {
                localConnection =
                        (HttpURLConnection) new URL(address).openConnection();

                localConnection.setConnectTimeout(5000);
                // A read timeout lets the worker retry if the stream stalls.
                localConnection.setReadTimeout(10000);
                localConnection.setUseCaches(false);

                synchronized (lock) {
                    if (!isCurrentStream(streamGeneration)) {
                        localConnection.disconnect();
                        return;
                    }
                    connection = localConnection;
                }

                localConnection.connect();
                input = new BufferedInputStream(
                        localConnection.getInputStream());

                ByteArrayOutputStream frame = new ByteArrayOutputStream();
                boolean readingFrame = false;
                int previous = -1;
                int current;

                while (isCurrentStream(streamGeneration)
                        && (current = input.read()) != -1) {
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

                            if (bitmap != null
                                    && isCurrentStream(streamGeneration)) {
                                ui.post(() -> {
                                    if (isCurrentStream(streamGeneration)) {
                                        setImageBitmap(bitmap);
                                    } else {
                                        bitmap.recycle();
                                    }
                                });
                            }

                            readingFrame = false;
                        }
                    }

                    previous = current;
                }
            } catch (Exception e) {
                if (isCurrentStream(streamGeneration)) {
                    Log.e(TAG, "MJPEG stream failed", e);
                }
            } finally {
                if (input != null) {
                    try {
                        input.close();
                    } catch (IOException ignored) {
                    }
                }

                if (localConnection != null) {
                    localConnection.disconnect();

                    synchronized (lock) {
                        if (connection == localConnection) {
                            connection = null;
                        }
                    }
                }
            }

            if (isCurrentStream(streamGeneration)) {
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private boolean isCurrentStream(long streamGeneration) {
        return running && generation == streamGeneration;
    }

    public void stopStream() {
        HttpURLConnection connectionToStop;
        Thread workerToStop;

        synchronized (lock) {
            running = false;
            generation++;

            connectionToStop = connection;
            connection = null;

            workerToStop = worker;
            worker = null;
        }

        if (connectionToStop != null) {
            connectionToStop.disconnect();
        }

        if (workerToStop != null) {
            workerToStop.interrupt();
        }
    }
}

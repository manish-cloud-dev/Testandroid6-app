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
import java.util.Locale;

public class MjpegView extends ImageView {
    private static final String TAG = "MjpegView";

    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 10000;
    private static final int RETRY_DELAY_MS = 1500;
    private static final int MAX_FRAME_BYTES = 4 * 1024 * 1024;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private volatile boolean running;
    private volatile long generation;
    private volatile HttpURLConnection connection;
    private volatile Thread worker;

    public MjpegView(Activity activity) {
        super(activity);
    }

    public void startStream(String address) {
        if (address == null || address.trim().length() == 0) {
            Log.e(TAG, "Cannot start stream: URL is empty");
            return;
        }

        stopStream();

        final String streamUrl = address.trim();
        final long streamGeneration;
        final Thread streamWorker;

        synchronized (lock) {
            streamGeneration = ++generation;
            running = true;

            streamWorker = new Thread(
                    () -> readStream(streamUrl, streamGeneration),
                    "MjpegView-Worker"
            );

            worker = streamWorker;
        }

        Log.d(TAG, "Starting stream: " + streamUrl);
        streamWorker.start();
    }

    private void readStream(String address, long streamGeneration) {
        while (isCurrentStream(streamGeneration)) {
            HttpURLConnection localConnection = null;
            BufferedInputStream input = null;

            try {
                localConnection =
                        (HttpURLConnection) new URL(address).openConnection();

                localConnection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                localConnection.setReadTimeout(READ_TIMEOUT_MS);
                localConnection.setUseCaches(false);
                localConnection.setRequestProperty(
                        "Accept", "multipart/x-mixed-replace,image/jpeg,*/*");
                localConnection.setRequestProperty("Connection", "Keep-Alive");

                synchronized (lock) {
                    if (!isCurrentStream(streamGeneration)) {
                        localConnection.disconnect();
                        return;
                    }
                    connection = localConnection;
                }

                localConnection.connect();

                int responseCode = localConnection.getResponseCode();
                String contentType = localConnection.getContentType();

                Log.d(TAG, "HTTP " + responseCode
                        + ", content-type=" + contentType
                        + ", URL=" + address);

                if (responseCode < 200 || responseCode >= 300) {
                    throw new IOException("HTTP response " + responseCode);
                }

                input = new BufferedInputStream(
                        localConnection.getInputStream());

                if (contentType != null
                        && contentType.toLowerCase(Locale.US)
                        .contains("multipart")) {
                    readMultipart(input, streamGeneration);
                } else {
                    Log.d(TAG, "No multipart content type; using JPEG marker parser");
                    readJpegFrames(input, streamGeneration);
                }
            } catch (Exception e) {
                if (isCurrentStream(streamGeneration)) {
                    Log.e(TAG, "MJPEG stream failed: " + e.getMessage(), e);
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
                    Thread.sleep(RETRY_DELAY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * Reads standard multipart MJPEG responses. Each part contains headers,
     * a blank line, then a JPEG image. Content-Length is used when present.
     */
    private void readMultipart(
            BufferedInputStream input,
            long streamGeneration
    ) throws IOException {
        while (isCurrentStream(streamGeneration)) {
            String line;
            int contentLength = -1;

            // Read headers until the empty line between headers and JPEG data.
            while (isCurrentStream(streamGeneration)) {
                line = readAsciiLine(input);

                if (line == null) {
                    return;
                }

                if (line.length() == 0) {
                    break;
                }

                String lower = line.toLowerCase(Locale.US);
                if (lower.startsWith("content-length:")) {
                    String value = line.substring(line.indexOf(':') + 1).trim();
                    try {
                        contentLength = Integer.parseInt(value);
                    } catch (NumberFormatException ignored) {
                        contentLength = -1;
                    }
                }
            }

            if (!isCurrentStream(streamGeneration)) {
                return;
            }

            byte[] jpeg;
            if (contentLength > 0) {
                if (contentLength > MAX_FRAME_BYTES) {
                    throw new IOException(
                            "Frame too large: " + contentLength + " bytes");
                }

                jpeg = readExactly(input, contentLength);
                if (jpeg == null) {
                    return;
                }
            } else {
                // Some MJPEG servers omit Content-Length. Read through JPEG EOI.
                jpeg = readOneJpegByMarkers(input);
                if (jpeg == null) {
                    return;
                }
            }

            displayJpeg(jpeg, streamGeneration);
        }
    }

    /**
     * Fallback parser for streams that aren't labeled multipart, or for
     * multipart parts without Content-Length.
     */
    private void readJpegFrames(
            BufferedInputStream input,
            long streamGeneration
    ) throws IOException {
        while (isCurrentStream(streamGeneration)) {
            byte[] jpeg = readOneJpegByMarkers(input);
            if (jpeg == null) {
                return;
            }
            displayJpeg(jpeg, streamGeneration);
        }
    }

    private byte[] readOneJpegByMarkers(BufferedInputStream input)
            throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        boolean readingFrame = false;
        int previous = -1;
        int current;

        while ((current = input.read()) != -1) {
            if (!readingFrame) {
                if (previous == 0xFF && current == 0xD8) {
                    frame.reset();
                    frame.write(0xFF);
                    frame.write(0xD8);
                    readingFrame = true;
                }
            } else {
                frame.write(current);

                if (frame.size() > MAX_FRAME_BYTES) {
                    throw new IOException(
                            "JPEG frame exceeded " + MAX_FRAME_BYTES + " bytes");
                }

                if (previous == 0xFF && current == 0xD9) {
                    return frame.toByteArray();
                }
            }

            previous = current;
        }

        return null;
    }

    private byte[] readExactly(BufferedInputStream input, int length)
            throws IOException {
        byte[] data = new byte[length];
        int offset = 0;

        while (offset < length && isRunning()) {
            int count = input.read(data, offset, length - offset);
            if (count == -1) {
                return null;
            }
            offset += count;
        }

        return offset == length ? data : null;
    }

    private String readAsciiLine(BufferedInputStream input) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int value;
        boolean sawAny = false;

        while ((value = input.read()) != -1) {
            sawAny = true;

            if (value == '\n') {
                break;
            }

            if (value != '\r') {
                line.write(value);
            }

            if (line.size() > 8192) {
                throw new IOException("Multipart header line too long");
            }
        }

        if (!sawAny && line.size() == 0) {
            return null;
        }

        return new String(line.toByteArray(), "US-ASCII");
    }

    private void displayJpeg(byte[] bytes, long streamGeneration) {
        if (!isCurrentStream(streamGeneration)) {
            return;
        }

        final Bitmap bitmap;
        try {
            bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (Exception e) {
            Log.e(TAG, "JPEG decode failed", e);
            return;
        }

        if (bitmap == null) {
            Log.e(TAG, "JPEG decoder returned null; frame bytes=" + bytes.length);
            return;
        }

        ui.post(() -> {
            if (isCurrentStream(streamGeneration)) {
                setImageBitmap(bitmap);
            } else {
                bitmap.recycle();
            }
        });
    }

    private boolean isRunning() {
        return running;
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

        Log.d(TAG, "Stream stopped");
    }
}

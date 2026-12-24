package com.example.rcdualstick;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

public class AxisPad extends View {
    public interface Listener {
        void changed(int value);
    }

    private final boolean vertical;
    private final Listener listener;

    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerMark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float position;
    private float downX;
    private float downY;
    private boolean dragging;

    public AxisPad(Activity activity, boolean vertical, Listener listener) {
        super(activity);
        this.vertical = vertical;
        this.listener = listener;

        float density = getResources().getDisplayMetrics().density;

        card.setColor(Color.rgb(30, 41, 59));
        track.setColor(Color.rgb(15, 23, 42));
        centerMark.setColor(Color.rgb(71, 85, 105));
        thumb.setColor(Color.rgb(6, 182, 212));

        text.setColor(Color.WHITE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(12 * density);

        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        setClickable(true);
    }

    public void reset() {
        position = 0;
        dragging = false;
        invalidate();

        if (listener != null) {
            listener.changed(0);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        float width = getWidth();
        float height = getHeight();
        if (width <= 0 || height <= 0) return;

        float density = getResources().getDisplayMetrics().density;
        float corner = 16 * density;
        float thumbRadius = Math.max(14 * density,
                Math.min(25 * density, Math.min(width, height) * 0.17f));

        canvas.drawRoundRect(
                new RectF(0, 0, width, height), corner, corner, card);

        if (vertical) {
            drawVertical(canvas, width, height, density, thumbRadius);
        } else {
            drawHorizontal(canvas, width, height, density, thumbRadius);
        }

        if (!isEnabled()) {
            Paint overlay = new Paint(Paint.ANTI_ALIAS_FLAG);
            overlay.setColor(0x990F172A);
            canvas.drawRoundRect(
                    new RectF(0, 0, width, height), corner, corner, overlay);
        }
    }

    private void drawVertical(
            Canvas canvas, float width, float height,
            float density, float thumbRadius) {
        float cx = width / 2f;
        float cy = height / 2f;
        float trackWidth = Math.min(width * 0.22f, 40 * density);
        float trackHeight = height * 0.68f;
        float top = cy - trackHeight / 2f;
        float bottom = cy + trackHeight / 2f;

        canvas.drawRoundRect(
                new RectF(cx - trackWidth / 2f, top,
                        cx + trackWidth / 2f, bottom),
                trackWidth / 2f, trackWidth / 2f, track);

        canvas.drawLine(cx - trackWidth * 0.28f, cy,
                cx + trackWidth * 0.28f, cy, centerMark);

        float labelInset = 7 * density;
        canvas.drawText("FORWARD +", cx,
                Math.min(height - labelInset, 16 * density), text);
        canvas.drawText("REVERSE -", cx,
                Math.max(12 * density, height - labelInset), text);

        float travel = Math.max(1, trackHeight / 2f - thumbRadius - 4 * density);
        canvas.drawCircle(cx, cy - position * travel, thumbRadius, thumb);
    }

    private void drawHorizontal(
            Canvas canvas, float width, float height,
            float density, float thumbRadius) {
        float cx = width / 2f;
        float cy = height / 2f;
        float trackHeight = Math.min(height * 0.32f, 34 * density);
        float trackWidth = width * 0.72f;
        float left = cx - trackWidth / 2f;
        float right = cx + trackWidth / 2f;

        canvas.drawRoundRect(
                new RectF(left, cy - trackHeight / 2f,
                        right, cy + trackHeight / 2f),
                trackHeight / 2f, trackHeight / 2f, track);

        canvas.drawLine(cx, cy - trackHeight * 0.28f,
                cx, cy + trackHeight * 0.28f, centerMark);

        // Keep labels inside the pad and reduce their size for narrow pads.
        float labelSize = Math.min(11 * density, width * 0.12f);
        text.setTextSize(Math.max(8 * density, labelSize));

        float labelY = Math.max(text.getTextSize() + 2 * density,
                cy - trackHeight / 2f - 4 * density);
        canvas.drawText("LEFT -", left, labelY, text);
        canvas.drawText("RIGHT +", right, labelY, text);

        float travel = Math.max(1, trackWidth / 2f - thumbRadius - 4 * density);
        canvas.drawCircle(cx + position * travel, cy, thumbRadius, thumb);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return true;

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                updatePosition(event);
                return true;

            case MotionEvent.ACTION_MOVE:
                if (dragging) updatePosition(event);
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    position = 0;
                    invalidate();

                    if (listener != null) listener.changed(0);
                    performClick();
                }
                return true;

            default:
                return true;
        }
    }

    private void updatePosition(MotionEvent event) {
        float density = getResources().getDisplayMetrics().density;
        float radius = Math.max(14 * density,
                Math.min(25 * density, Math.min(getWidth(), getHeight()) * 0.17f));

        if (vertical) {
            float travel = Math.max(1, getHeight() * 0.34f - radius - 4 * density);
            position = (getHeight() / 2f - event.getY()) / travel;
        } else {
            float travel = Math.max(1, getWidth() * 0.36f - radius - 4 * density);
            position = (event.getX() - getWidth() / 2f) / travel;
        }

        position = Math.max(-1f, Math.min(1f, position));
        invalidate();

        if (listener != null) {
            listener.changed(Math.round(position * 255));
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }
}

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
    private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float pos = 0;

    public AxisPad(Activity activity, boolean vertical, Listener listener) {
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

    public void reset() {
        pos = 0;
        invalidate();
        listener.changed(0);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        float width = getWidth();
        float height = getHeight();
        float cx = width / 2f;
        float cy = height / 2f;

        canvas.drawRoundRect(new RectF(0, 0, width, height), 22, 22, card);

        if (vertical) {
            float trackHeight = height * 0.68f;

            canvas.drawRoundRect(
                    new RectF(
                            cx - 20,
                            cy - trackHeight / 2f,
                            cx + 20,
                            cy + trackHeight / 2f),
                    20, 20, track);

            canvas.drawText("FORWARD +", cx, 20, text);
            canvas.drawText("REVERSE -", cx, height - 7, text);

            float travel = Math.max(1, trackHeight / 2f - 24);

            // Vertical movement: positive throttle moves the thumb upward.
            canvas.drawCircle(cx, cy - pos * travel, 24, thumb);
        } else {
            float trackWidth = width * 0.70f;

            canvas.drawRoundRect(
                    new RectF(
                            cx - trackWidth / 2f,
                            cy - 17,
                            cx + trackWidth / 2f,
                            cy + 17),
                    17, 17, track);

            canvas.drawText("LEFT -", 36, cy - 24, text);
            canvas.drawText("RIGHT +", width - 36, cy - 24, text);

            float travel = Math.max(1, trackWidth / 2f - 24);
            canvas.drawCircle(cx + pos * travel, cy, 24, thumb);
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
                float travel = Math.max(1, getHeight() * 0.34f - 24);
                pos = (getHeight() / 2f - event.getY()) / travel;
            } else {
                float travel = Math.max(1, getWidth() * 0.35f - 24);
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

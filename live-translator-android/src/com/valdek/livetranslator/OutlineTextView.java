package com.valdek.livetranslator;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.widget.TextView;

/** TextView that draws a black outline around its text, so it stays readable on any video without a background. */
final class OutlineTextView extends TextView {
    private final float stroke;
    private boolean drawing;

    OutlineTextView(Context c, float strokePx) {
        super(c);
        stroke = strokePx;
    }

    @Override protected void onDraw(Canvas canvas) {
        ColorStateList fill = getTextColors();
        Paint p = getPaint();
        drawing = true;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(stroke);
        setTextColor(Color.BLACK);
        super.onDraw(canvas);
        p.setStyle(Paint.Style.FILL);
        setTextColor(fill);
        super.onDraw(canvas);
        drawing = false;
    }

    @Override public void invalidate() { if (!drawing) super.invalidate(); }
}

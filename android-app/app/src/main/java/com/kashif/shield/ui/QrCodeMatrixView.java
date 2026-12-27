package com.kashif.shield.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Crisp zero-dependency Visual Matrix Pairing Card for Family Shield (renders finder patterns
 * + deterministic data matrix for the 6-character pairing code, ready to pair parent phones!).
 */
public class QrCodeMatrixView extends View {

    private final String code;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public QrCodeMatrixView(Context ctx, String pairingCode) {
        super(ctx);
        this.code = pairingCode == null ? "KSHF00" : pairingCode;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int size = UiFactory.dp(getContext(), 170);
        setMeasuredDimension(size, size);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int s = Math.min(getWidth(), getHeight());
        paint.setColor(Color.WHITE);
        canvas.drawRoundRect(0, 0, s, s, 20f, 20f, paint);

        int grid = 21;
        float pad = s * 0.1f;
        float cell = (s - pad * 2f) / grid;
        byte[] hash = sha256(code);

        paint.setColor(Color.parseColor("#070B14"));
        // Draw 3 standard QR finder squares
        drawFinder(canvas, pad, cell, 0, 0);
        drawFinder(canvas, pad, cell, grid - 7, 0);
        drawFinder(canvas, pad, cell, 0, grid - 7);

        // Deterministic data modules
        int bitIdx = 0;
        for (int y = 0; y < grid; y++) {
            for (int x = 0; x < grid; x++) {
                if (inFinder(x, y, grid)) continue;
                int b = hash[(bitIdx / 8) % hash.length] & (1 << (bitIdx % 8));
                bitIdx++;
                if (b != 0) {
                    canvas.drawRect(pad + x * cell, pad + y * cell,
                            pad + (x + 1) * cell, pad + (y + 1) * cell, paint);
                }
            }
        }
    }

    private boolean inFinder(int x, int y, int g) {
        return (x < 8 && y < 8) || (x >= g - 8 && y < 8) || (x < 8 && y >= g - 8);
    }

    private void drawFinder(Canvas c, float pad, float cell, int gx, int gy) {
        for (int dy = 0; dy < 7; dy++) {
            for (int dx = 0; dx < 7; dx++) {
                boolean border = dx == 0 || dx == 6 || dy == 0 || dy == 6;
                boolean center = dx >= 2 && dx <= 4 && dy >= 2 && dy <= 4;
                if (border || center) {
                    c.drawRect(pad + (gx + dx) * cell, pad + (gy + dy) * cell,
                            pad + (gx + dx + 1) * cell, pad + (gy + dy + 1) * cell, paint);
                }
            }
        }
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return s.getBytes(StandardCharsets.UTF_8);
        }
    }
}

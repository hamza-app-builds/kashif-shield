package com.kashif.shield.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * Custom Native Vector Financial Chart View (60fps, zero external dependencies).
 * Renders Income vs Expense visual bars & ratio donut completely offline!
 */
public class FinanceChartView extends View {

    private double income;
    private double expense;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    public FinanceChartView(Context ctx, double income, double expense) {
        super(ctx);
        this.income = Math.max(0, income);
        this.expense = Math.max(0, expense);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = UiFactory.dp(getContext(), 130);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        float pad = UiFactory.dp(getContext(), 14);
        float total = (float) (income + expense);

        // Donut chart on the right side (RTL friendly)
        float diameter = h - pad * 2;
        float left = w - pad - diameter;
        oval.set(left, pad, left + diameter, pad + diameter);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(UiFactory.dp(getContext(), 14));
        paint.setColor(Color.parseColor("#1E293B"));
        canvas.drawOval(oval, paint);

        if (total > 0f) {
            float incSweep = (float) ((income / total) * 360.0);
            paint.setColor(UiFactory.COLOR_EMERALD);
            canvas.drawArc(oval, -90f, incSweep, false, paint);
            paint.setColor(UiFactory.COLOR_DANGER);
            canvas.drawArc(oval, -90f + incSweep, 360f - incSweep, false, paint);
        }

        // Bar indicators on the left
        paint.setStyle(Paint.Style.FILL);
        float barMaxW = Math.max(40f, left - pad * 2);
        float maxVal = (float) Math.max(1.0, Math.max(income, expense));

        paint.setTextSize(UiFactory.dp(getContext(), 12));
        paint.setColor(UiFactory.COLOR_EMERALD);
        canvas.drawText("الوارد: " + Math.round(income) + " ج.م", pad, pad + UiFactory.dp(getContext(), 16), paint);
        canvas.drawRoundRect(pad, pad + UiFactory.dp(getContext(), 24),
                pad + (float) (barMaxW * (income / maxVal)), pad + UiFactory.dp(getContext(), 38), 12f, 12f, paint);

        paint.setColor(UiFactory.COLOR_DANGER);
        canvas.drawText("المصاريف: " + Math.round(expense) + " ج.م", pad, pad + UiFactory.dp(getContext(), 64), paint);
        canvas.drawRoundRect(pad, pad + UiFactory.dp(getContext(), 72),
                pad + (float) (barMaxW * (expense / maxVal)), pad + UiFactory.dp(getContext(), 86), 12f, 12f, paint);
    }
}

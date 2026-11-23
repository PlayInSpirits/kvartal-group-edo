package ru.kvartalgroup.edo;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

final class EdoIcon extends View {
    private final String kind;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    EdoIcon(Context context, String kind, int color) {
        super(context);
        this.kind = kind;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.65f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size = Math.min(getWidth() - getPaddingLeft() - getPaddingRight(),
                getHeight() - getPaddingTop() - getPaddingBottom());
        canvas.save();
        canvas.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
        canvas.scale(size / 24, size / 24);
        switch (kind) {
            case "clients":
                canvas.drawCircle(9, 8, 3, paint);
                canvas.drawArc(3, 12.5f, 15, 22.5f, 181, 178, false, paint);
                canvas.drawArc(13, 5, 20, 11, -85, 173, false, paint);
                canvas.drawArc(13, 12.5f, 22, 22.5f, 270, 88, false, paint);
                break;
            case "team":
                canvas.drawLine(12, 2.8f, 5, 6, paint);
                canvas.drawLine(12, 2.8f, 19, 6, paint);
                canvas.drawLine(5, 6, 5, 11, paint);
                canvas.drawLine(19, 6, 19, 11, paint);
                canvas.drawArc(5, 1, 19, 21, 0, 180, false, paint);
                canvas.drawLine(8.5f, 11.5f, 11, 14, paint);
                canvas.drawLine(11, 14, 15.5f, 9.5f, paint);
                break;
            case "profile":
                canvas.drawCircle(12, 7.5f, 3.5f, paint);
                canvas.drawArc(5, 12.5f, 19, 24, 181, 178, false, paint);
                break;
            case "signing":
                canvas.drawRoundRect(3, 3, 16, 21, 2.4f, 2.4f, paint);
                canvas.drawLine(6.5f, 8, 12.5f, 8, paint);
                canvas.drawLine(6.5f, 12, 11, 12, paint);
                canvas.drawLine(14, 16.5f, 20.5f, 10, paint);
                canvas.drawLine(20.5f, 10, 22, 11.5f, paint);
                canvas.drawLine(22, 11.5f, 15.5f, 18, paint);
                canvas.drawLine(15.5f, 18, 13, 19, paint);
                canvas.drawLine(13, 19, 14, 16.5f, paint);
                break;
            default:
                canvas.drawRoundRect(5, 3, 19, 21, 2.5f, 2.5f, paint);
                canvas.drawLine(8.5f, 8.5f, 15.5f, 8.5f, paint);
                canvas.drawLine(8.5f, 12, 15.5f, 12, paint);
                canvas.drawLine(8.5f, 15.5f, 13, 15.5f, paint);
        }
        canvas.restore();
    }
}

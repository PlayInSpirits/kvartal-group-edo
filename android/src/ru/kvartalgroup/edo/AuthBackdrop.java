package ru.kvartalgroup.edo;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Paints the photo once, with locally blurred copies under the two glass surfaces. */
final class AuthBackdrop extends View {
    private final View header;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF imageBounds = new RectF();
    private final RectF formBounds = new RectF();
    private final Path roundedForm = new Path();
    private final int[] origin = new int[2];
    private final int[] position = new int[2];
    private Bitmap photo;
    private Bitmap formBlur;
    private Bitmap navigationBlur;
    private View form;
    private View viewport;
    private int navigationBottom;
    private boolean fullBlur;

    AuthBackdrop(Context context, View header) {
        super(context);
        this.header = header;
    }

    void setForm(View form, View viewport) {
        this.form = form;
        this.viewport = viewport;
        invalidate();
    }

    void setFullBlur(boolean enabled) {
        if (fullBlur == enabled) return;
        fullBlur = enabled;
        invalidate();
    }

    void setNavigationBottom(int inset) {
        if (navigationBottom == inset) return;
        navigationBottom = inset;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (photo == null) {
            photo = BitmapFactory.decodeResource(getResources(), R.drawable.login_building);
            Bitmap sample = Bitmap.createScaledBitmap(photo, 144,
                    Math.round(144f * photo.getHeight() / photo.getWidth()), true);
            formBlur = blur(sample, 5);
            navigationBlur = blur(sample, 1);
            sample.recycle();
        }
        float scale = Math.max((float) getWidth() / photo.getWidth(), (float) getHeight() / photo.getHeight());
        float width = photo.getWidth() * scale;
        float height = photo.getHeight() * scale;
        float x = (getWidth() - width) / 2;
        float y = (getHeight() - height) / 2;
        imageBounds.set(x, y, x + width, y + height);
        paint.setAlpha(255);
        canvas.drawBitmap(fullBlur ? formBlur : photo, null, imageBounds, paint);

        getLocationInWindow(origin);
        float headerBottom = topOf(header) + header.getHeight();
        paint.setColor(0x700f1412);
        canvas.drawRect(0, 0, getWidth(), headerBottom, paint);
        if (fullBlur) {
            paint.setColor(0xd0f6f5fc);
            canvas.drawRect(0, headerBottom, getWidth(), getHeight(), paint);
        }
        paint.setAlpha(255);

        if (form != null && form.getWidth() > 0) {
            float viewportTop = topOf(viewport);
            float formTop = topOf(form);
            float formLeft = position[0] - origin[0];
            float radius = 19 * getResources().getDisplayMetrics().density;
            formBounds.set(formLeft, formTop, formLeft + form.getWidth(), formTop + form.getHeight());
            roundedForm.rewind();
            roundedForm.addRoundRect(formBounds, radius, radius, Path.Direction.CW);
            int save = canvas.save();
            canvas.clipRect(0, viewportTop, getWidth(), viewportTop + viewport.getHeight());
            canvas.clipPath(roundedForm);
            canvas.drawBitmap(formBlur, null, imageBounds, paint);
            canvas.restoreToCount(save);
        }

        if (navigationBottom > 0) {
            int save = canvas.save();
            canvas.clipRect(0, getHeight() - navigationBottom, getWidth(), getHeight());
            canvas.drawBitmap(navigationBlur, null, imageBounds, paint);
            canvas.drawColor(0x320e1512);
            canvas.restoreToCount(save);
        }
    }

    private int topOf(View view) {
        view.getLocationInWindow(position);
        return position[1] - origin[1];
    }

    private static Bitmap blur(Bitmap sample, int radius) {
        int width = sample.getWidth();
        int height = sample.getHeight();
        int[] source = new int[width * height];
        int[] intermediate = new int[source.length];
        sample.getPixels(source, 0, width, 0, 0, width, height);
        blurPass(source, intermediate, width, height, radius, true);
        blurPass(intermediate, source, width, height, radius, false);
        return Bitmap.createBitmap(source, width, height, Bitmap.Config.ARGB_8888);
    }

    private static void blurPass(int[] source, int[] output, int width, int height, int radius, boolean horizontal) {
        int samples = radius * 2 + 1;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int red = 0, green = 0, blue = 0;
                for (int offset = -radius; offset <= radius; offset++) {
                    int column = horizontal ? Math.max(0, Math.min(width - 1, x + offset)) : x;
                    int row = horizontal ? y : Math.max(0, Math.min(height - 1, y + offset));
                    int pixel = source[row * width + column];
                    red += (pixel >> 16) & 255;
                    green += (pixel >> 8) & 255;
                    blue += pixel & 255;
                }
                output[y * width + x] = 0xff000000 | (red / samples << 16)
                        | (green / samples << 8) | blue / samples;
            }
        }
    }
}

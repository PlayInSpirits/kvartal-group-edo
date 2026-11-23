package ru.kvartalgroup.edo;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

final class PdfPage {
    final Bitmap image;
    final int index;
    final int count;

    private PdfPage(Bitmap image, int index, int count) {
        this.image = image;
        this.index = index;
        this.count = count;
    }

    static PdfPage render(File cache, byte[] bytes, int index) throws IOException {
        File file = File.createTempFile("edo-pdf-", ".pdf", cache);
        try {
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(bytes);
            }
            try (ParcelFileDescriptor input = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer renderer = new PdfRenderer(input);
                 PdfRenderer.Page page = renderer.openPage(index)) {
                double scale = Math.min(1500.0 / page.getWidth(), 2000.0 / page.getHeight());
                int width = Math.max(1, (int) Math.round(page.getWidth() * scale));
                int height = Math.max(1, (int) Math.round(page.getHeight() * scale));
                Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                image.eraseColor(Color.WHITE);
                page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                return new PdfPage(image, index, renderer.getPageCount());
            }
        } catch (IOException | IllegalArgumentException | SecurityException error) {
            throw new Api.ApiException("Не удалось открыть PDF. Проверьте, что файл читается и открывается без пароля.");
        } finally {
            file.delete();
        }
    }
}

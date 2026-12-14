package dev.linoid.core;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import com.caverock.androidsvg.SVG;
import com.caverock.androidsvg.SVGParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class AppIcons {
    private final AppCatalog catalog;
    private final List<String> directories = new ArrayList<>();

    AppIcons(AppCatalog catalog) {
        this.catalog = catalog;
        SVG.setInternalEntitiesEnabled(false);
        for (String base : catalog.bases) {
            for (String size : new String[]{"256x256", "192x192", "128x128", "scalable", "512x512",
                    "96x96", "64x64", "48x48", "32x32", "24x24", "16x16"})
                directory(base + "/icons/hicolor/" + size + "/apps/");
            directory(base + "/icons/");
            directory(base + "/pixmaps/");
        }
    }

    private void directory(String path) {
        try (var dir = GuestFiles.resolve(catalog.root, path)) {
            if (OsConstants.S_ISDIR(Os.fstat(dir.getFileDescriptor()).st_mode)) directories.add(path);
        } catch (IOException | ErrnoException ignored) {
            // Most data directories only contain a subset of icon sizes.
        }
    }

    Bitmap image(AppCatalog.Item item, int size) {
        Bitmap image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        if (item.desktop() == null || !load(canvas, item.desktop().icon())) fallback(canvas, item);
        return image;
    }

    private boolean load(Canvas canvas, String icon) {
        if (icon.isEmpty() || icon.length() > 1024 || icon.contains("\0")) return false;
        if (icon.startsWith("/")) return draw(canvas, icon.substring(1));
        if (icon.contains("/")) return false;
        for (String dir : directories) {
            if (icon.endsWith(".png") || icon.endsWith(".svg")) {
                if (draw(canvas, dir + icon)) return true;
            } else if (draw(canvas, dir + icon + ".png") || draw(canvas, dir + icon + ".svg")) return true;
        }
        return false;
    }

    private boolean draw(Canvas canvas, String path) {
        try (var file = GuestFiles.resolve(catalog.root, path)) {
            var fd = file.getFileDescriptor();
            var stat = Os.fstat(fd);
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size <= 0 || stat.st_size > 2_097_152) return false;
            int size = canvas.getWidth();
            if (path.endsWith(".svg")) {
                // No embedded images, external resources or XML entity expansion.
                byte[] bytes = new byte[(int) stat.st_size];
                for (int offset = 0; offset < bytes.length;) {
                    int n = Os.read(fd, bytes, offset, bytes.length - offset);
                    if (n <= 0) return false;
                    offset += n;
                }
                String xml = new String(bytes, StandardCharsets.UTF_8);
                if (xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY") || xml.contains("<image")
                        || xml.contains("data:")) return false;
                SVG.getFromString(xml).renderToCanvas(canvas, new RectF(0, 0, size, size));
                return true;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFileDescriptor(fd, null, options);
            int longest = Math.max(options.outWidth, options.outHeight);
            if (longest <= 0 || longest > 4096) return false;
            options.inJustDecodeBounds = false;
            options.inSampleSize = Math.max(1, Integer.highestOneBit(longest / size));
            Bitmap bitmap = BitmapFactory.decodeFileDescriptor(fd, null, options);
            if (bitmap == null) return false;
            float ratio = (float) size / Math.max(bitmap.getWidth(), bitmap.getHeight());
            float x = (size - bitmap.getWidth() * ratio) / 2, y = (size - bitmap.getHeight() * ratio) / 2;
            canvas.drawBitmap(bitmap, null, new RectF(x, y, size - x, size - y), new Paint(Paint.FILTER_BITMAP_FLAG));
            return true;
        } catch (IOException | ErrnoException | SVGParseException | RuntimeException invalid) {
            return false;
        }
    }

    private static void fallback(Canvas canvas, AppCatalog.Item item) {
        Ui.Icon icon = item == AppCatalog.TERMINAL ? Ui.Icon.TERMINAL : item == AppCatalog.FILES ? Ui.Icon.FILES
                : switch (item.desktop().command()) {
                    case "linoid-analogclock" -> Ui.Icon.CLOCK;
                    case "linoid-calculator" -> Ui.Icon.CALCULATOR;
                    default -> item.desktop().terminal() ? Ui.Icon.TERMINAL : Ui.Icon.APPS;
                };
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        canvas.save();
        canvas.scale(canvas.getWidth() / 32f, canvas.getHeight() / 32f);
        paint.setColor(icon == Ui.Icon.TERMINAL ? Ui.INK : icon == Ui.Icon.FILES ? Ui.BLUE : Ui.TEAL);
        canvas.drawRoundRect(0, 0, 32, 32, 8, 8, paint);
        paint.setColor(icon == Ui.Icon.TERMINAL ? Ui.MINT : Ui.WHITE);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(2.2f);
        canvas.translate(4, 4);
        canvas.drawPath(icon.path, paint);
        canvas.restore();
    }
}

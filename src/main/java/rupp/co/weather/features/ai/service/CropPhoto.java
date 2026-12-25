package rupp.co.weather.features.ai.service;

import org.springframework.http.HttpStatus;
import rupp.co.weather.common.exceptions.ApiException;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** An uploaded photo, made smaller before it is sent to the AI. A small file can still open into a huge picture. */
record CropPhoto(byte[] bytes, String mimeType) {

    static final long MAX_PIXELS = 25_000_000;
    private static final int MAX_SIDE = 1024;
    private static final int SMALL_ENOUGH_BYTES = 250_000;
    /** Two photos at a time for the whole server. */
    private static final Semaphore SLOTS = new Semaphore(2);

    /** Reads only the header, so a refused photo is never opened. WebP is never opened by this server. */
    static void requireSafeSize(byte[] bytes, String mimeType) {
        if ("image/webp".equals(mimeType)) return;
        ImageReader reader = null;
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw unreadable();
            reader = readers.next();
            reader.setInput(in, true, true);
            if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) {
                throw new ApiException(HttpStatus.BAD_REQUEST,
                        "This photo is too large. Please choose one of 25 megapixels or less. · រូបភាពនេះធំពេក។ សូមជ្រើសរូបភាពមិនលើស ២៥ មេហ្គាភិចសែល។");
            }
        } catch (IOException ex) {
            throw unreadable();
        } finally {
            if (reader != null) reader.dispose();
        }
    }

    static CropPhoto shrink(byte[] original, String mimeType) {
        if (original == null || "image/webp".equals(mimeType) || original.length <= SMALL_ENOUGH_BYTES) {
            return new CropPhoto(original, mimeType);
        }
        boolean slot = false;
        try {
            slot = SLOTS.tryAcquire(10, TimeUnit.SECONDS);
            if (!slot) throw ApiException.serviceUnavailable("Many photos are being checked. Please try again in a minute.");
            byte[] smaller = toSmallJpeg(original);
            return smaller != null && smaller.length < original.length
                    ? new CropPhoto(smaller, "image/jpeg") : new CropPhoto(original, mimeType);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw ApiException.serviceUnavailable("Photo check interrupted. Please try again.");
        } catch (IOException ex) {
            throw unreadable();
        } finally {
            if (slot) SLOTS.release();
        }
    }

    private static byte[] toSmallJpeg(byte[] original) throws IOException {
        BufferedImage src = ImageIO.read(new ByteArrayInputStream(original));
        var writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (src == null || !writers.hasNext()) return null;
        double scale = Math.min(1.0, (double) MAX_SIDE / Math.max(src.getWidth(), src.getHeight()));
        int width = Math.max(1, (int) Math.round(src.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(src.getHeight() * scale));
        BufferedImage rgb = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rgb.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageWriter writer = writers.next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.82f);
            writer.write(null, new IIOImage(rgb, null, null), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private static ApiException unreadable() {
        return new ApiException(HttpStatus.BAD_REQUEST, "This photo could not be read. Please choose another one. · មិនអាចអានរូបភាពនេះបានទេ។ សូមជ្រើសរូបភាពផ្សេង។");
    }
}

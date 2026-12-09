package com.vms.visitor_management;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;
import javax.imageio.ImageIO;
import org.springframework.mock.web.MockMultipartFile;

public final class PhotoFixture {
    private static final byte[] JPEG = generate();

    public static MockMultipartFile upload() {
        return new MockMultipartFile("photo", "visitor.jpg", "image/jpeg", JPEG);
    }

    public static int size() { return JPEG.length; }

    private static byte[] generate() {
        var image = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        var random = new Random(2026);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, random.nextInt(1 << 24));
            }
        }
        var output = new ByteArrayOutputStream();
        try {
            ImageIO.write(image, "JPEG", output);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        return output.toByteArray();
    }
}

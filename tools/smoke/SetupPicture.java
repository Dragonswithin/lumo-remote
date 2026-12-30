/**
 * Draws the setup code of docs/bluetooth-setup.md for the emulator's virtual camera: QR version 4,
 * error correction M, mask 0 and a white margin of 4 modules on a dark screen. The emulator fits the
 * picture into a 4:3 scene and gives an upright phone only the left 42 % of it, so the code is drawn
 * there and with 12 pixels per module instead of the TV's 16. Usage: java -cp zxing-core.jar
 * SetupPicture.java OUTPUT.png HEX. Text after "text:" becomes an ordinary code. A file after
 * "screen:" is a whole TV picture, which is only scaled, so that the phone sees what the TV drew.
 * Used through setupPhone.mjs. The content appears in no output.
 */
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import javax.imageio.ImageIO;

class SetupPicture {
    private static final int WIDTH = 1440;
    private static final int HEIGHT = 1080;
    /** The middle of what an upright phone sees. */
    private static final int CENTER = 304;
    private static final int MODULE = 12;

    /** Fills the visible part with the TV, in a finer scene so that a code keeps 10 pixels per module. */
    private static BufferedImage screen(File file) throws Exception {
        var tv = ImageIO.read(file);
        var picture = new BufferedImage(2 * WIDTH, 2 * HEIGHT, BufferedImage.TYPE_INT_RGB);
        var canvas = picture.createGraphics();
        canvas.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        var width = 4 * CENTER - 16;
        var height = width * tv.getHeight() / tv.getWidth();
        canvas.drawImage(tv, 8, HEIGHT - height / 2, width, height, null);
        return picture;
    }

    public static void main(String[] arguments) throws Exception {
        if (arguments[1].startsWith("screen:")) {
            ImageIO.write(screen(new File(arguments[1].substring(7))), "png", new File(arguments[0]));
            return;
        }
        var plain = arguments[1].startsWith("text:");
        var content = plain ? arguments[1].substring(5)
            : new String(HexFormat.of().parseHex(arguments[1]), StandardCharsets.ISO_8859_1);
        var code = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, Map.of(
            EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M, EncodeHintType.QR_VERSION, 4,
            EncodeHintType.QR_MASK_PATTERN, 0, EncodeHintType.MARGIN, 4));
        var picture = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        var canvas = picture.createGraphics();
        canvas.setColor(new Color(24, 26, 32));
        canvas.fillRect(0, 0, WIDTH, HEIGHT);
        var side = code.getWidth() * MODULE;
        canvas.translate(CENTER - side / 2, (HEIGHT - side) / 2);
        for (var y = 0; y < code.getHeight(); y++) for (var x = 0; x < code.getWidth(); x++) {
            canvas.setColor(code.get(x, y) ? Color.BLACK : Color.WHITE);
            canvas.fillRect(x * MODULE, y * MODULE, MODULE, MODULE);
        }
        ImageIO.write(picture, "png", new File(arguments[0]));
    }
}

package com.marketplace.backend.service;

import com.marketplace.backend.exception.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Slider puzzle ("kéo mảnh ghép") before creating an account or sending a password-reset e-mail:
 *  1. create(): a generated picture with a jigsaw-shaped hole, and the piece cut from it; only the server knows
 *     where the hole is (the piece's height is given, its x is not)
 *  2. verify(): the buyer drags the piece; the x it was dropped at must be within a few pixels of the hole, the
 *     drag must take human time and not be a single jump. One try per picture. Success gives a token
 *  3. consume(): register / forgot-password spends the token, once, within 5 minutes
 * Kept in memory: a challenge lives 2 minutes, a token 5. Rate limits (LoginGuard) still apply behind it.
 */
@Service
public class CaptchaService {

    static final int W = 310, H = 160;          // picture
    static final int S = 42, R = 8;             // piece: square side, knob radius
    static final int BOX = S + 2 * R;           // piece image size
    static final int TOLERANCE = 6;             // px
    static final long CHALLENGE_MS = 2 * 60_000L, TOKEN_MS = 5 * 60_000L, MIN_DRAG_MS = 250;

    record Challenge(int x, long expires) {}

    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();
    private final Map<String, Long> tokens = new ConcurrentHashMap<>();
    private final LoginGuard guard;
    private final boolean enabled;

    public CaptchaService(LoginGuard guard, @Value("${app.captcha.enabled:true}") boolean enabled) {
        this.guard = guard;
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    /** { id, image, piece (data: URLs), pieceY, width, height, pieceSize } */
    public Map<String, Object> create(String ip) {
        guard.checkCaptcha(ip);
        cleanUp();
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        int x = rnd.nextInt(BOX + 30, W - BOX - 6), y = rnd.nextInt(6, H - BOX - 6);
        BufferedImage bg = background(rnd);
        Shape shape = piece(x, y);

        BufferedImage piece = new BufferedImage(BOX, BOX, BufferedImage.TYPE_INT_ARGB);
        Graphics2D p = piece.createGraphics();
        smooth(p);
        p.translate(-x, -y);
        p.setClip(shape);
        p.drawImage(bg, 0, 0, null);
        p.setClip(null);
        p.setStroke(new BasicStroke(2f));
        p.setColor(new Color(255, 255, 255, 230));
        p.draw(shape);
        p.dispose();

        Graphics2D g = bg.createGraphics();
        smooth(g);
        g.setColor(new Color(0, 0, 0, 120));
        g.fill(shape);
        g.setStroke(new BasicStroke(1.5f));
        g.setColor(new Color(255, 255, 255, 170));
        g.draw(shape);
        g.dispose();

        String id = UUID.randomUUID().toString();
        challenges.put(id, new Challenge(x, System.currentTimeMillis() + CHALLENGE_MS));
        return AdminUserService.map("id", id, "image", png(bg), "piece", png(piece), "pieceY", y,
                "width", W, "height", H, "pieceSize", BOX);
    }

    /**
     * x: where the piece was dropped (picture pixels); durationMs: press to release; trail: x positions sampled
     * while dragging. { ok, token? } - a wrong answer burns the picture: ask for a new one.
     */
    public Map<String, Object> verify(String id, Double x, Long durationMs, List<Number> trail) {
        Challenge c = id == null ? null : challenges.remove(id);
        if (c == null || c.expires() < System.currentTimeMillis()) return Map.of("ok", false, "message", "Hình đã hết hạn, vui lòng thử lại");
        boolean placed = x != null && Math.abs(x - c.x()) <= TOLERANCE;
        boolean human = durationMs != null && durationMs >= MIN_DRAG_MS && durationMs <= CHALLENGE_MS
                && trail != null && trail.stream().map(n -> Math.round(n.doubleValue())).distinct().count() >= 4;
        if (!placed || !human) return Map.of("ok", false, "message", placed ? "Thao tác không hợp lệ, vui lòng thử lại" : "Chưa khớp, vui lòng thử lại");
        String token = UUID.randomUUID().toString();
        tokens.put(token, System.currentTimeMillis() + TOKEN_MS);
        return Map.of("ok", true, "token", token);
    }

    /** Spends the token of a solved puzzle (register, forgot password). */
    public void consume(String token) {
        if (!enabled) return;
        Long expires = token == null ? null : tokens.remove(token);
        if (expires == null || expires < System.currentTimeMillis()) {
            throw new ApiException("Vui lòng hoàn thành bước xác minh (kéo mảnh ghép) trước khi tiếp tục", HttpStatus.BAD_REQUEST);
        }
    }

    // ==================== drawing ====================

    // the jigsaw piece with its top-left corner at (x, y): a square, a knob on top and one on the right
    static Shape piece(int x, int y) {
        Area a = new Area(new Rectangle2D.Double(x + R, y + R, S, S));
        a.add(new Area(new Ellipse2D.Double(x + R + S / 2.0 - R, y, 2 * R, 2 * R)));
        a.add(new Area(new Ellipse2D.Double(x + R + S - R, y + R + S / 2.0 - R, 2 * R, 2 * R)));
        a.subtract(new Area(new Ellipse2D.Double(x + R - R, y + R + S / 2.0 - R, 2 * R, 2 * R)));   // a notch on the left
        return a;
    }

    // a random picture: a soft gradient, translucent shapes and lines, so the hole cannot be found by colour alone
    private static BufferedImage background(Random rnd) {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        smooth(g);
        float hue = rnd.nextFloat();
        g.setPaint(new GradientPaint(0, 0, Color.getHSBColor(hue, 0.55f, 0.95f), W, H, Color.getHSBColor((hue + 0.25f) % 1, 0.65f, 0.75f)));
        g.fillRect(0, 0, W, H);
        for (int i = 0; i < 28; i++) {
            Color c = Color.getHSBColor(rnd.nextFloat(), 0.4f + rnd.nextFloat() * 0.5f, 0.5f + rnd.nextFloat() * 0.5f);
            g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 60 + rnd.nextInt(110)));
            int d = 14 + rnd.nextInt(60), cx = rnd.nextInt(W), cy = rnd.nextInt(H);
            switch (rnd.nextInt(3)) {
                case 0 -> g.fillOval(cx - d / 2, cy - d / 2, d, d);
                case 1 -> g.fillRect(cx - d / 2, cy - d / 3, d, d * 2 / 3);
                default -> g.fillPolygon(new int[]{cx, cx + d / 2, cx - d / 2}, new int[]{cy - d / 2, cy + d / 2, cy + d / 2}, 3);
            }
        }
        g.setStroke(new BasicStroke(1.2f));
        for (int i = 0; i < 10; i++) {
            g.setColor(new Color(255, 255, 255, 50 + rnd.nextInt(80)));
            g.drawLine(rnd.nextInt(W), rnd.nextInt(H), rnd.nextInt(W), rnd.nextInt(H));
        }
        g.dispose();
        return img;
    }

    private static void smooth(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    }

    private static String png(BufferedImage img) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void cleanUp() {
        long now = System.currentTimeMillis();
        challenges.values().removeIf(c -> c.expires() < now);
        tokens.values().removeIf(t -> t < now);
    }
}

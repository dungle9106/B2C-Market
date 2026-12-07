package com.marketplace.backend.service;

import com.marketplace.backend.exception.ApiException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** Slider puzzle: only a drop near the hole, dragged like a person, gives a token; a token and a picture serve once. */
class CaptchaServiceTest {

    final CaptchaService captcha = new CaptchaService(mock(LoginGuard.class), true);
    static final List<Number> TRAIL = List.of(0, 12, 35, 60, 92, 120);

    // where the hole is: the test reads it, a client never can
    int holeX(String id) throws Exception {
        Field f = CaptchaService.class.getDeclaredField("challenges");
        f.setAccessible(true);
        return ((Map<String, CaptchaService.Challenge>) f.get(captcha)).get(id).x();
    }

    @Test
    void pictureAndPieceAreGeneratedWithoutGivingTheAnswer() {
        Map<String, Object> c = captcha.create("1.2.3.4");
        assertThat((String) c.get("image")).startsWith("data:image/png;base64,");
        assertThat((String) c.get("piece")).startsWith("data:image/png;base64,");
        assertThat(c).doesNotContainKey("x").containsKeys("pieceY", "width", "height", "pieceSize");
    }

    @Test
    void closeEnoughDropGivesATokenThatRegisterSpendsOnce() throws Exception {
        String id = (String) captcha.create("ip").get("id");
        Map<String, Object> r = captcha.verify(id, holeX(id) + 4.0, 900L, TRAIL);
        assertThat(r.get("ok")).isEqualTo(true);
        String token = (String) r.get("token");
        captcha.consume(token);
        assertThatThrownBy(() -> captcha.consume(token)).isInstanceOf(ApiException.class);
    }

    @Test
    void wrongPlaceBurnsThePicture() throws Exception {
        String id = (String) captcha.create("ip").get("id");
        int x = holeX(id);
        assertThat(captcha.verify(id, x + 20.0, 900L, TRAIL).get("ok")).isEqualTo(false);
        assertThat(captcha.verify(id, (double) x, 900L, TRAIL).get("ok")).isEqualTo(false);   // no second try
    }

    @Test
    void instantJumpIsNotAPerson() throws Exception {
        String id = (String) captcha.create("ip").get("id");
        assertThat(captcha.verify(id, (double) holeX(id), 40L, TRAIL).get("ok")).isEqualTo(false);
        String id2 = (String) captcha.create("ip").get("id");
        assertThat(captcha.verify(id2, (double) holeX(id2), 900L, List.of(0, 150)).get("ok")).isEqualTo(false);
    }

    @Test
    void registerWithoutPuzzleIsRefusedUnlessTurnedOff() {
        assertThatThrownBy(() -> captcha.consume(null)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> captcha.consume("made-up")).isInstanceOf(ApiException.class);
        new CaptchaService(mock(LoginGuard.class), false).consume(null);
    }
}

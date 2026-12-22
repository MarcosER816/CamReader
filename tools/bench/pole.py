"""An artificial pole fixed to the camera (D-061, Mark's idea): a shaded, slightly worn grey post over the whole height, in the
middle of the picture, [percent] of its width wide. The colour pictures the detector sees; the grey ones get the same post
from app/src/test/java/com/motionscout/track/Pole.kt."""
import cv2
import numpy as np

_posts = {}


def span(w, percent):
    n = w * percent / 100
    return round((w - n) / 2), round((w + n) / 2)


def post(h, w, percent):
    k = (h, w, percent)
    if k not in _posts:
        a, b = span(w, percent); n = b - a; u = (np.arange(n) + .5) / n * 2 - 1
        shade = 70 + 110 * np.sqrt(np.clip(1 - u * u, 0, 1)) * (.75 + .25 * u); r = np.random.default_rng(3)
        grain = cv2.resize(r.normal(0, 1, (h // 24 + 2, max(2, n // 8 + 1))).astype(np.float32), (n, h), interpolation=cv2.INTER_CUBIC) * 9
        im = np.clip(shade[None, :] + grain, 0, 255)
        _posts[k] = a, b, np.stack([im * .97, im, im * 1.02], 2).clip(0, 255).astype(np.uint8)
    return _posts[k]


def paint(bgr, percent):
    h, w = bgr.shape[:2]; a, b, p = post(h, w, percent); out = bgr.copy(); out[:, a:b] = p
    return out

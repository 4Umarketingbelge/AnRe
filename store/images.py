"""Картинки для страницы в Google Play: иконка, баннер и подписанные экраны.

Сначала экраны: ./gradlew :app:testPlayDebugUnitTest --tests '*StoreShots' -Pscreenshots
Потом: python3 store/images.py (нужен Pillow). Результат лежит в store/ru-RU и store/en-US.
"""
import random
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parent.parent
SHOTS = ROOT / "app/build/screenshots"
FONTS = ROOT / "app/src/main/res/font"
GOLD, VIOLET, LIGHT = (232, 201, 136), (167, 150, 208), (236, 231, 220)

TEXT = {
    "ru-RU": ("ru", "Личная библиотека\nбез рекламы и регистрации", {
        "home": "Продолжайте с того же места", "reader": "Страница, на которой\nхорошо читать", "word": "Значение слова без интернета",
        "library": "Вся библиотека на одной полке", "style": "Шрифт, цвета и поля под себя", "night": "Мягкие темы для вечера", "stats": "Время чтения и цели",
    }),
    "en-US": ("en", "Your own library,\nno ads and no account", {
        "home": "Pick up where you left off", "reader": "A page that is\neasy to read", "library": "Your whole library on one shelf",
        "style": "Your fonts, colours and margins", "night": "Soft themes for the evening", "stats": "Reading time and goals",
    }),
}


def font(size, weight=400):
    f = ImageFont.truetype(str(FONTS / "literata.ttf"), size)
    try:
        axes = f.get_variation_axes()
        f.set_variation_by_axes([weight if b"eight" in a["name"] else min(max(size, a["minimum"]), a["maximum"]) for a in axes])
    except OSError:
        pass
    return f


def gradient(w, h, top, bottom):
    strip = Image.new("RGB", (1, h))
    for y in range(h):
        k = y / (h - 1)
        strip.putpixel((0, y), tuple(round(a + (b - a) * k) for a, b in zip(top, bottom)))
    return strip.resize((w, h))


def logo(size):
    """Знак из ic_launcher_foreground.xml: рисуется вчетверо крупнее и уменьшается, чтобы линии были гладкими."""
    n = size * 4
    im = Image.new("RGBA", (n, n))
    d = ImageDraw.Draw(im)
    k = n / 24

    def line(points, colour, width):
        p = [(x * k, y * k) for x, y in points]
        d.line(p, fill=colour, width=round(width * k), joint="curve")
        for x, y in p:
            r = width * k / 2
            d.ellipse((x - r, y - r, x + r, y + r), fill=colour)

    line([(12, 11.5), (4, 7.5), (4, 16.5), (12, 21), (20, 16.5), (20, 7.5), (12, 11.5), (12, 21)], GOLD, 1.4)
    line([(12, 2.5), (14.6, 5.6), (12, 8.7), (9.4, 5.6), (12, 2.5)], VIOLET, 1.3)
    return im.resize((size, size), Image.LANCZOS)


def icon():
    # Система показывает от значка середину 72 из 108; знак в ней занимает 48.
    im = Image.new("RGBA", (512, 512), (17, 17, 19, 255))
    mark = logo(round(512 * 48 / 72))
    im.alpha_composite(mark, ((512 - mark.width) // 2,) * 2)
    return im


def banner(tagline):
    s = 2
    w, h = 1024 * s, 500 * s
    im = gradient(w, h, (43, 47, 92), (96, 78, 130)).convert("RGBA")
    glow = Image.new("RGBA", (w, h))
    ImageDraw.Draw(glow).ellipse((1560, 90, 1760, 290), fill=GOLD + (150,))
    im.alpha_composite(glow.filter(ImageFilter.GaussianBlur(70)))
    d = ImageDraw.Draw(im)
    d.ellipse((1600, 130, 1720, 250), fill=(236, 208, 150))
    rnd = random.Random(7)
    for _ in range(70):
        x, y, r = rnd.randrange(w), rnd.randrange(h // 2), rnd.choice((1, 2, 2, 3))
        d.ellipse((x - r, y - r, x + r, y + r), fill=(220, 214, 240))
    for base, height, colour, seed in ((760, 170, (66, 58, 108), 3), (860, 130, (47, 43, 84), 5), (950, 70, (33, 31, 62), 9)):
        rnd = random.Random(seed)
        points = [(x, base - rnd.randrange(height)) for x in range(0, w + 200, 170)]
        d.polygon([(0, h)] + points + [(w, h)], fill=colour)
    title, small = font(190, 600), font(62)
    lines = tagline.split("\n")
    block = 250 + 56 + max(d.textlength("AnRe", title), *(d.textlength(t, small) for t in lines))
    x = round((w - block) / 2)
    mark = logo(290)
    im.alpha_composite(mark, (x - 40, 330))
    x += 306
    d.text((x, 240), "AnRe", font=title, fill=LIGHT)
    for i, t in enumerate(lines):
        d.text((x + 6, 500 + i * 84), t, font=small, fill=(226, 217, 238))
    return im.convert("RGB").resize((1024, 500), Image.LANCZOS)


def phone(shot, caption):
    """1080 на 1920: подпись занимает меньше пятой части, как просит Google."""
    w, h = 1080, 1920
    im = gradient(w, h, (50, 47, 92), (30, 28, 52))
    screen = Image.open(shot).convert("RGB")
    sw = 880
    screen = screen.resize((sw, round(screen.height * sw / screen.width)), Image.LANCZOS)
    top = h - screen.height - 40
    mask = Image.new("L", screen.size)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, screen.width - 1, screen.height - 1), 40, fill=255)
    im.paste(screen, ((w - sw) // 2, top), mask)
    d = ImageDraw.Draw(im)
    lines, f = caption.split("\n"), font(60, 600)
    y = (top - 78 * len(lines)) / 2
    for i, t in enumerate(lines):
        assert d.textlength(t, f) <= 1000, t
        d.text((w / 2, y + 78 * i + 39), t, font=f, fill=LIGHT, anchor="mm")
    return im


for place, (lang, tagline, captions) in TEXT.items():
    out = ROOT / "store" / place / "images"
    out.mkdir(parents=True, exist_ok=True)
    for old in out.glob("*.*"):
        old.unlink()
    banner(tagline).save(out / "feature-graphic.png", optimize=True)
    for i, (name, caption) in enumerate(captions.items(), 1):
        phone(SHOTS / f"store-{lang}-{name}.png", caption).save(out / f"phone-{i}-{name}.jpg", quality=93, subsampling=0)
    for i, name in enumerate(("home", "library", "reader", "stats"), 1):
        Image.open(SHOTS / f"store-{lang}-tablet-{name}.png").convert("RGB").save(out / f"tablet-{i}-{name}.jpg", quality=93, subsampling=0)
icon().save(ROOT / "store/icon.png")

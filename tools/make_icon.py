"""Make the app's icon again from face.png. Needs PyQt6.

    python tools/make_icon.py

The picture has coarse pixels. An icon is 72 of them across, and phones show the middle 48 in a
shape of their own, so the sign for a connection is kept clear of the corners.
"""
from pathlib import Path

from PyQt6.QtCore import Qt
from PyQt6.QtGui import QColor, QImage

HERE = Path(__file__).resolve().parent
RES = HERE.parent / "app" / "src" / "main" / "res"
YELLOW, BLACK = QColor("#fff000"), QColor("#0a0700")
WAVES = ("..#######..", ".#.......#.", "#..#####..#", "..#.....#..", "....###....", "...#...#...",
         ".....#.....", ".....#.....")
ACROSS, EDGE = 72, 12
MIDDLE, WIDE = EDGE + 33.5, 9.5  # Of the sign.


def save(image: QImage, name: str) -> None:
    image.scaled(ACROSS * 6, ACROSS * 6).save(str(RES / "mipmap-xxxhdpi" / f"{name}.png"))


def vector(name: str, size: int, across: float) -> None:
    """The waves alone, in one colour that the phone chooses."""
    left, top = (across - 11) / 2, (across - 8) / 2
    path = "".join(f"M{left + x:g},{top + y:g}h1v1h-1z" for y, line in enumerate(WAVES)
                   for x, cell in enumerate(line) if cell == "#")
    (RES / "drawable" / f"{name}.xml").write_text(
        f'<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="{size}dp"\n'
        f'    android:height="{size}dp" android:viewportWidth="{across:g}" android:viewportHeight="{across:g}">\n'
        f'    <path android:fillColor="#ffffff" android:pathData="{path}" />\n</vector>\n', "utf-8")


face = QImage(str(HERE / "face.png")).convertToFormat(QImage.Format.Format_ARGB32)
back = QImage(ACROSS, ACROSS, QImage.Format.Format_ARGB32)
sign = QImage(ACROSS, ACROSS, QImage.Format.Format_ARGB32)
sign.fill(Qt.GlobalColor.transparent)
for y in range(ACROSS):
    for x in range(ACROSS):
        # Beyond the picture its edge goes on. It is only seen while a launcher moves the icon.
        back.setPixelColor(x, y, face.pixelColor(min(47, max(0, x - EDGE)), min(47, max(0, y - EDGE))))
        away = ((x + 0.5 - MIDDLE) ** 2 + (y + 0.5 - MIDDLE) ** 2) ** 0.5
        if away < WIDE:
            sign.setPixelColor(x, y, YELLOW if away < WIDE - 1.2 else BLACK)
for y, line in enumerate(WAVES):
    for x, cell in enumerate(line):
        if cell == "#":
            sign.setPixelColor(int(MIDDLE - 5.5) + x, int(MIDDLE - 4.5) + y, BLACK)
save(back, "icon_back")
save(sign, "icon_front")
vector("waves", 24, 13)
vector("icon_mono", 108, 28)

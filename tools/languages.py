"""Take the translations that this app uses from the desktop app, beside texts that only this one has.

    python tools/languages.py <the desktop app's repository>
"""
import json
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent
TARGET = HERE / "app" / "src" / "main" / "assets" / "languages"
LANGUAGES = "en", "de", "es", "fr", "ja", "ko", "pt", "zh_CN", "zh_TW"
# Only in this app: the text, and its translations in the order of the languages.
OWN = {
    "Android did not allow the VPN connection.": (
        "Android hat die VPN-Verbindung nicht erlaubt.",
        "Android no ha permitido la conexión VPN.",
        "Android n’a pas autorisé la connexion VPN.",
        "Android が VPN 接続を許可しませんでした。",
        "Android에서 VPN 연결을 허용하지 않았습니다.",
        "O Android não permitiu a conexão VPN.",
        "Android 未允许建立 VPN 连接。",
        "Android 未允許建立 VPN 連線。"),
    "Connection problems": (
        "Verbindungsprobleme", "Problemas de conexión", "Problèmes de connexion", "接続の問題", "연결 문제",
        "Problemas de conexão", "连接问题", "連線問題"),
    "Try again": (
        "Erneut versuchen", "Volver a intentar", "Réessayer", "再試行", "다시 시도", "Tentar novamente", "重试", "重試"),
}


def used() -> set[str]:
    """Texts in quotes that some language translates."""
    return {json.loads(f'"{text.replace("$", chr(36))}"') for path in HERE.glob("*/src/main/kotlin/**/*.kt")
            for text in re.findall(r'"((?:[^"\\\n]|\\[n"\\])+)"', path.read_text("utf-8"))}


def main(desktop: str) -> None:
    texts = used()
    for number, language in enumerate(LANGUAGES):
        found = json.loads((Path(desktop) / "immersionvpn" / "languages" / f"{language}.json").read_text("utf-8"))
        chosen = {key: value for key, value in found["texts"].items() if key in texts}
        if number:
            chosen |= {key: values[number - 1] for key, values in OWN.items()}
        (TARGET / f"{language}.json").write_text(json.dumps(
            {"texts": chosen, "countries": found["countries"]}, ensure_ascii=False, indent=1) + "\n", "utf-8", newline="\n")
        print(language, len(chosen), "texts,", len(found["countries"]), "countries")


main(sys.argv[1])

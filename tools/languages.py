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
    "Same as the phone": (
        "Wie auf dem Telefon", "Igual que en el teléfono", "Comme sur le téléphone", "スマホの設定に合わせる", "휴대전화와 동일",
        "Igual ao telefone", "跟随手机", "跟隨手機"),
    "You sign in on Netflix's own page. The app does not read your password. It keeps the session on this phone, where "
    "other apps cannot read it, and you can sign out in the settings.": (
        "Sie melden sich auf der Seite von Netflix an. Die App liest Ihr Passwort nicht. Sie bewahrt die Sitzung auf diesem "
        "Telefon auf, wo andere Apps sie nicht lesen können, und Sie können sich in den Einstellungen abmelden.",
        "Inicias sesión en la página de Netflix. La aplicación no lee tu contraseña. Guarda la sesión en este teléfono, donde "
        "otras aplicaciones no pueden leerla, y puedes cerrarla en los ajustes.",
        "Vous vous connectez sur la page de Netflix. L'application ne lit pas votre mot de passe. Elle garde la session sur ce "
        "téléphone, où les autres applications ne peuvent pas la lire, et vous pouvez vous déconnecter dans les paramètres.",
        "ログインはNetflixのページで行います。アプリがパスワードを読み取ることはありません。ログイン状態は、ほかのアプリが読めない形でこのスマホに保存され、設定からログアウトできます。",
        "넷플릭스 페이지에서 로그인합니다. 앱은 비밀번호를 읽지 않습니다. 로그인 상태는 다른 앱이 읽을 수 없게 이 휴대전화에 저장되며, 설정에서 로그아웃할 수 있습니다.",
        "Você entra na página da própria Netflix. O aplicativo não lê sua senha. Ele guarda a sessão neste telefone, onde outros "
        "aplicativos não podem lê-la, e você pode sair nas configurações.",
        "您在 Netflix 自己的页面上登录。应用不会读取您的密码。登录状态保存在这部手机上，其他应用无法读取，您可以在设置中退出登录。",
        "您在 Netflix 自己的頁面上登入。應用程式不會讀取您的密碼。登入狀態儲存在這支手機上，其他應用程式無法讀取，您可以在設定中登出。"),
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

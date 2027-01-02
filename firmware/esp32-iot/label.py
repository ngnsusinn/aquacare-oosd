"""Print a private device label from USB status. Requires qrcode."""
import argparse
import getpass
import re
from pathlib import Path
from urllib.parse import urlsplit

import qrcode


def qr_svg(payload, x):
    code = qrcode.QRCode(border=4)
    code.add_data(payload)
    rows = code.get_matrix()
    path = "".join(f"M{i} {j}h1v1h-1z" for j, row in enumerate(rows)
                   for i, black in enumerate(row) if black)
    return (f'<svg x="{x}" y="135" width="235" height="235" '
            f'viewBox="0 0 {len(rows)} {len(rows)}"><path fill="black" d="{path}"/></svg>')


def label(mac, password, url):
    mac = mac.replace(":", "").upper()
    if not re.fullmatch("[0-9A-F]{12}", mac) or not re.fullmatch("[a-z0-9]{10}", password):
        raise ValueError("Check MAC and SoftAP PASS from status")
    if urlsplit(url).scheme != "https" or not urlsplit(url).hostname or "?" in url or "#" in url:
        raise ValueError("Expected HTTPS activation URL without query or fragment")
    ssid = "AquaCare-Setup-" + mac[-4:]
    wifi = qr_svg(f"WIFI:T:WPA;S:{ssid};P:{password};;", 32)
    activation = qr_svg(f"{url}?mac={mac}", 333)
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="90mm" height="63mm" viewBox="0 0 600 420">
<rect width="600" height="420" fill="white"/>
<g font-family="Arial,sans-serif" fill="#073e47" font-size="22">
<text x="27" y="40" font-size="30" font-weight="bold">AquaCare</text>
<text x="573" y="40" text-anchor="end">MAC  {mac}</text>
<text x="27" y="83">WiFi  {ssid}</text><text x="27" y="119">Mật khẩu  {password}</text>
<text x="573" y="119" text-anchor="end">Chỉ WiFi 2,4 GHz</text>
{wifi}{activation}
<g text-anchor="middle"><text x="150" y="394">1. Kết nối WiFi</text>
<text x="450" y="394">2. Kích hoạt</text></g></g></svg>"""


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("mac")
    parser.add_argument("url")
    args = parser.parse_args()
    svg = label(args.mac, getpass.getpass("SoftAP PASS: "), args.url)
    Path("build").mkdir(exist_ok=True)
    output = Path("build") / (args.mac.replace(":", "").upper() + ".svg")
    output.write_text(svg, encoding="utf-8")
    print(output)

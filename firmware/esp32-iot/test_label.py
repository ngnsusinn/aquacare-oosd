"""Run with python -m unittest test_label (requires opencv-python)."""
import re
import unittest
import xml.etree.ElementTree as ET

import cv2
import numpy as np

from label import label


class LabelTest(unittest.TestCase):
    def test_printed_codes(self):
        svg = label("44:1b:f6:fd:ca:24", "abcdefgh23", "https://example.org/activate")
        codes = []
        for qr in ET.fromstring(svg).findall(".//{*}svg"):
            size = int(qr.attrib["viewBox"].split()[-1])
            pixels = np.full((size, size), 255, dtype=np.uint8)
            for x, y in re.findall(r"M([0-9]+) ([0-9]+)h1v1h-1z", qr[0].attrib["d"]):
                pixels[int(y), int(x)] = 0
            image = cv2.resize(pixels, None, fx=8, fy=8, interpolation=cv2.INTER_NEAREST)
            codes.append(cv2.QRCodeDetector().detectAndDecode(image)[0])
        self.assertEqual(codes, [
            "WIFI:T:WPA;S:AquaCare-Setup-CA24;P:abcdefgh23;;",
            "https://example.org/activate?mac=441BF6FDCA24",
        ])

    def test_invalid_inputs(self):
        for mac, password, url in [
            ("xyz", "abcdefgh23", "https://example.org"),
            ("441BF6FDCA24", "short", "https://example.org"),
            ("441BF6FDCA24", "abcdefgh23", "http://example.org"),
        ]:
            with self.assertRaises(ValueError):
                label(mac, password, url)

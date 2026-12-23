import shutil
import tempfile
import unittest
from pathlib import Path

import cv2
import numpy as np
from extract_frames import extract_frames


class FrameNamingTest(unittest.TestCase):
    def test_sessions_and_time_order(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            clip = root / "20261224_B1_01" / "raw" / "bua-an.avi"
            clip.parent.mkdir(parents=True)
            writer = cv2.VideoWriter(
                str(clip), cv2.VideoWriter_fourcc(*"MJPG"), 1, (32, 32)
            )
            self.assertTrue(writer.isOpened())
            try:
                for i in range(120):
                    writer.write(np.full((32, 32, 3), i, dtype=np.uint8))
            finally:
                writer.release()

            second = root / clip.name
            shutil.copyfile(clip, second)
            extract_frames(clip, root / "one", 1)
            extract_frames(second, root / "two", 1, session="20261225_B1_02")
            for folder, session in [
                ("one", "20261224_B1_01"),
                ("two", "20261225_B1_02"),
            ]:
                names = sorted(p.name for p in (root / folder).glob("*.jpg"))
                expected = [f"{session}_bua-an_{i * 1000:07d}.jpg" for i in range(120)]
                self.assertEqual(names, expected)


if __name__ == "__main__":
    unittest.main()

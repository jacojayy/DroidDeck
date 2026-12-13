import json
import os
import runpy
import tempfile
import unittest
from pathlib import Path
from unittest import mock

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"
T = runpy.run_path(str(BIN / "droiddeck-trainers"))
G = T["main"].__globals__


class TrainersTest(unittest.TestCase):
    def test_a_session_process_named_after_the_game_is_not_the_game(self):
        lines = {
            100: "/usr/bin/env -i BL_TRAINER_GAME=/root/Games/Game/Game.exe /usr/local/bin/droiddeck-session run",
            200: "/usr/bin/env -i /root/Games/Game/Game.exe",
            300: "droiddeck-trainers /root/session/trainers.json /root/Games/Game/Game.exe",
            400: "wineserver -p",
        }
        with mock.patch("os.listdir", return_value=[str(pid) for pid in lines]), \
             mock.patch.dict(G, {"cmdline": lambda pid: lines[int(pid)]}):
            self.assertTrue(G["running"]("Game.exe", {100, 200}))
            self.assertFalse(G["running"]("Game.exe", {100, 200, 300}))

    def test_a_trainer_joins_its_games_prefix_with_its_arguments(self):
        calls = []
        with mock.patch("subprocess.Popen", side_effect=lambda argv, **kwargs: calls.append(argv) or mock.Mock()):
            G["start"]({"exe": "/root/Games/Game/Trainer.exe", "args": "-hotkeys",
                        "delay": 5, "app": 2147483648, "dir": "/root/Games/Game"})
        self.assertEqual(calls, [[
            G["RUNNER"], "--attach", "2147483648", "--dir", "/root/Games/Game",
            "--options", "-hotkeys", "--", "/root/Games/Game/Trainer.exe",
        ]])

    def test_the_list_starts_in_order_once_the_game_is_running(self):
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as listing:
            json.dump([{"exe": "/g/A.exe", "delay": 0, "app": "1"},
                       {"exe": "/g/B.exe", "delay": 0, "app": "1"}], listing)
        started = []
        try:
            with mock.patch("os.access", return_value=True), \
                 mock.patch.dict(G, {
                     "launchers": lambda: {1},
                     "wait_for": lambda name, skip, seconds: True,
                     "pause": lambda seconds, name, skip: True,
                     "start": lambda entry: started.append(entry["exe"]),
                 }):
                self.assertEqual(G["main"]([listing.name, "/root/Games/Game/Game.exe"]), 0)
        finally:
            os.unlink(listing.name)
        self.assertEqual(started, ["/g/A.exe", "/g/B.exe"])


if __name__ == "__main__":
    unittest.main()
